package main

import (
	"encoding/json"
	"log"
	"net"
	"net/http"
	"sync"
	"time"

	"github.com/gorilla/websocket"
	"github.com/pion/turn/v4"
)

// Signaling: clients send {"type":..., "to":"192.168.x.x", ...}. The server only relays,
// replacing "to" with the verified sender ("from", "fromName"). SDP/ICE content is never stored.
var relayTypes = map[string]bool{"call": true, "answer": true, "ice": true, "hangup": true, "reject": true, "busy": true}

const closeReplaced = 4001 // client must not auto-reconnect on this code

type client struct {
	conn *websocket.Conn
	send chan []byte
	once sync.Once
}

func (c *client) close(code int, why string) {
	c.once.Do(func() {
		c.conn.WriteControl(websocket.CloseMessage, websocket.FormatCloseMessage(code, why), time.Now().Add(time.Second))
		close(c.send)
	})
}

type hub struct {
	a     *app
	mu    sync.Mutex
	conns map[string]*client // number -> one live connection
}

func newHub(a *app) *hub { return &hub{a: a, conns: map[string]*client{}} }

func (h *hub) online(num string) bool {
	h.mu.Lock()
	defer h.mu.Unlock()
	return h.conns[num] != nil
}

func (h *hub) kick(num string) {
	h.mu.Lock()
	c := h.conns[num]
	delete(h.conns, num)
	h.mu.Unlock()
	if c != nil {
		c.close(closeReplaced, "session ended")
	}
}

var upgrader = websocket.Upgrader{
	ReadBufferSize: 4096, WriteBufferSize: 4096,
	// Native apps and bots send no Origin; browsers would, and are not a supported client.
	CheckOrigin: func(r *http.Request) bool { return r.Header.Get("Origin") == "" },
}

func (h *hub) serve(w http.ResponseWriter, r *http.Request, u *User) {
	conn, err := upgrader.Upgrade(w, r, nil)
	if err != nil {
		return
	}
	c := &client{conn: conn, send: make(chan []byte, 32)}
	me, myName := u.Number, u.Username

	h.mu.Lock()
	old := h.conns[me]
	h.conns[me] = c
	h.mu.Unlock()
	if old != nil {
		old.close(closeReplaced, "logged in elsewhere")
	}

	// Admin may have disabled/deleted the account between auth and registration.
	h.a.st.mu.Lock()
	cur := h.a.st.byID(u.ID)
	valid := cur != nil && !cur.Disabled && cur.Number == me && cur.TokenVer == u.TokenVer
	h.a.st.mu.Unlock()
	if !valid {
		h.kick(me)
		conn.Close()
		return
	}

	// TURN address = the address this client reached us on (Tailscale, LAN or public IP).
	host := r.Host
	if hh, _, err := net.SplitHostPort(host); err == nil {
		host = hh
	}
	go h.writer(c, me, host)

	hello, _ := json.Marshal(map[string]any{"type": "hello", "number": me, "username": myName, "ice": h.iceServers(me, host)})
	c.trySend(hello)

	conn.SetReadLimit(64 << 10)
	conn.SetReadDeadline(time.Now().Add(70 * time.Second))
	conn.SetPongHandler(func(string) error { return conn.SetReadDeadline(time.Now().Add(70 * time.Second)) })
	for {
		_, data, err := conn.ReadMessage()
		if err != nil {
			break
		}
		conn.SetReadDeadline(time.Now().Add(70 * time.Second))
		var m map[string]any
		if json.Unmarshal(data, &m) != nil {
			continue
		}
		typ, _ := m["type"].(string)
		if typ == "ping" {
			c.trySend([]byte(`{"type":"pong"}`))
			continue
		}
		to, _ := m["to"].(string)
		if !relayTypes[typ] || to == "" || to == me {
			continue
		}
		delete(m, "to")
		m["from"], m["fromName"] = me, myName
		out, _ := json.Marshal(m)
		h.mu.Lock()
		target := h.conns[to]
		h.mu.Unlock()
		if target == nil || !target.trySend(out) {
			if typ == "call" {
				resp, _ := json.Marshal(map[string]any{"type": "unavailable", "from": to, "callId": m["callId"]})
				c.trySend(resp)
			}
		}
	}

	h.mu.Lock()
	if h.conns[me] == c {
		delete(h.conns, me)
	}
	h.mu.Unlock()
	c.close(websocket.CloseNormalClosure, "")
}

// trySend never blocks the relay loop; a full queue means a dead peer.
func (c *client) trySend(b []byte) (ok bool) {
	defer func() {
		if recover() != nil { // send on closed channel
			ok = false
		}
	}()
	select {
	case c.send <- b:
		return true
	default:
		return false
	}
}

// iceServers returns fresh TURN credentials (24 h). Re-sent every 6 h so long-lived
// connections never call with expired credentials.
func (h *hub) iceServers(num, host string) []map[string]any {
	user, pass, _ := turn.GenerateLongTermTURNRESTCredentials(h.a.turnSecret(), num, 24*time.Hour)
	return []map[string]any{{
		"urls":       []string{"turn:" + net.JoinHostPort(host, itoa(h.a.turnPort)) + "?transport=udp"},
		"username":   user,
		"credential": pass,
	}}
}

func (h *hub) writer(c *client, num, host string) {
	ping := time.NewTicker(25 * time.Second)
	refresh := time.NewTicker(6 * time.Hour)
	defer func() {
		ping.Stop()
		refresh.Stop()
		c.conn.Close()
	}()
	for {
		select {
		case b, ok := <-c.send:
			if !ok {
				return
			}
			c.conn.SetWriteDeadline(time.Now().Add(10 * time.Second))
			if err := c.conn.WriteMessage(websocket.TextMessage, b); err != nil {
				log.Printf("ws write: %v", err)
				return
			}
		case <-refresh.C:
			b, _ := json.Marshal(map[string]any{"type": "ice", "ice": h.iceServers(num, host)})
			c.conn.SetWriteDeadline(time.Now().Add(10 * time.Second))
			if err := c.conn.WriteMessage(websocket.TextMessage, b); err != nil {
				return
			}
		case <-ping.C:
			c.conn.SetWriteDeadline(time.Now().Add(10 * time.Second))
			if err := c.conn.WriteMessage(websocket.PingMessage, nil); err != nil {
				return
			}
		}
	}
}
