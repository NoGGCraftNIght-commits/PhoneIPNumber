package main

import (
	"bytes"
	"encoding/json"
	"net"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/gorilla/websocket"
	"github.com/pion/turn/v4"
)

type tc struct {
	t   *testing.T
	url string
}

func (c tc) do(method, path, token string, body any) (int, map[string]any) {
	var buf bytes.Buffer
	if body != nil {
		json.NewEncoder(&buf).Encode(body)
	}
	req, _ := http.NewRequest(method, c.url+path, &buf)
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	res, err := http.DefaultClient.Do(req)
	if err != nil {
		c.t.Fatal(err)
	}
	defer res.Body.Close()
	var out map[string]any
	json.NewDecoder(res.Body).Decode(&out)
	return res.StatusCode, out
}

func (c tc) want(code int, method, path, token string, body any) map[string]any {
	c.t.Helper()
	got, out := c.do(method, path, token, body)
	if got != code {
		c.t.Fatalf("%s %s: want %d got %d %v", method, path, code, got, out)
	}
	return out
}

func TestFlow(t *testing.T) {
	st, err := openStore(filepath.Join(t.TempDir(), "db.json"))
	if err != nil {
		t.Fatal(err)
	}
	a := newApp(st, "127.0.0.1", 34780)
	a.setupCode = "ABCDE-FGHIJ"
	srv := httptest.NewServer(a.routes())
	defer srv.Close()
	c := tc{t, srv.URL}

	// setup
	c.want(403, "POST", "/api/setup", "", map[string]string{"code": "WRONG", "username": "boss", "password": "password1"})
	adm := c.want(200, "POST", "/api/setup", "", map[string]string{"code": "abcde-fghij", "username": "Boss", "password": "password1"})
	c.want(409, "POST", "/api/setup", "", map[string]string{"code": "ABCDE-FGHIJ", "username": "x2", "password": "password1"})
	admTok := adm["token"].(string)
	if adm["user"].(map[string]any)["number"] != "192.168.0.1" {
		t.Fatal("admin number")
	}

	// users
	c.want(201, "POST", "/api/users", admTok, map[string]any{"username": "anna", "password": "annapass1"})
	c.want(400, "POST", "/api/users", admTok, map[string]any{"username": "anna", "password": "annapass1"})
	c.want(400, "POST", "/api/users", admTok, map[string]any{"username": "ben", "password": "benpass12", "number": "192.168.0.2"}) // taken by anna
	c.want(400, "POST", "/api/users", admTok, map[string]any{"username": "ben", "password": "benpass12", "number": "192.168.1.256"})
	c.want(400, "POST", "/api/users", admTok, map[string]any{"username": "ben", "password": "benpass12", "role": "admin"})
	c.want(201, "POST", "/api/users", admTok, map[string]any{"username": "ben", "password": "benpass12", "number": "192.168.7.7"})
	bot := c.want(201, "POST", "/api/users", admTok, map[string]any{"username": "bot1", "role": "bot"})
	botKey := bot["apiKey"].(string)
	if !strings.HasPrefix(botKey, "pip_") {
		t.Fatal("bot key")
	}

	anna := c.want(200, "POST", "/api/login", "", map[string]any{"username": "anna", "password": "annapass1"})
	annaTok := anna["token"].(string)
	c.want(403, "POST", "/api/login", "", map[string]any{"username": "anna", "password": "annapass1", "admin": true})
	c.want(200, "POST", "/api/login", "", map[string]any{"username": "boss", "password": "password1", "admin": true})
	c.want(403, "GET", "/api/users", annaTok, nil)
	c.want(401, "GET", "/api/users", "garbage", nil)
	c.want(200, "GET", "/api/me", botKey, nil)
	c.want(401, "POST", "/api/login", "", map[string]any{"username": "bot1", "password": ""})

	// brute force lock
	for i := 0; i < 5; i++ {
		c.want(401, "POST", "/api/login", "", map[string]any{"username": "ben", "password": "nope"})
	}
	c.want(429, "POST", "/api/login", "", map[string]any{"username": "ben", "password": "benpass12"})

	// signaling: anna calls the bot
	wsURL := "ws" + strings.TrimPrefix(srv.URL, "http") + "/api/ws"
	dial := func(tok string) *websocket.Conn {
		h := http.Header{"Authorization": {"Bearer " + tok}}
		ws, _, err := websocket.DefaultDialer.Dial(wsURL, h)
		if err != nil {
			t.Fatal(err)
		}
		var hello map[string]any
		ws.ReadJSON(&hello)
		if hello["type"] != "hello" {
			t.Fatal("no hello", hello)
		}
		return ws
	}
	wa, wb := dial(annaTok), dial(botKey)
	wa.WriteJSON(map[string]any{"type": "call", "to": "192.168.0.3", "callId": "c1", "sdp": "x"})
	var got map[string]any
	wb.SetReadDeadline(time.Now().Add(2 * time.Second))
	if err := wb.ReadJSON(&got); err != nil || got["from"] != "192.168.0.2" || got["fromName"] != "anna" || got["sdp"] != "x" {
		t.Fatal("relay", got, err)
	}
	wa.WriteJSON(map[string]any{"type": "call", "to": "192.168.9.9", "callId": "c2"})
	wa.SetReadDeadline(time.Now().Add(2 * time.Second))
	if err := wa.ReadJSON(&got); err != nil || got["type"] != "unavailable" {
		t.Fatal("unavailable", got, err)
	}

	// disabling kicks the live connection
	list := c.want(200, "GET", "/api/users", admTok, nil)
	_ = list
	c.want(200, "PATCH", "/api/users/2", admTok, map[string]any{"disabled": true})
	wa.SetReadDeadline(time.Now().Add(2 * time.Second))
	if _, _, err := wa.ReadMessage(); !websocket.IsCloseError(err, closeReplaced) {
		t.Fatal("expected kick", err)
	}
	c.want(403, "GET", "/api/me", annaTok, nil)
	c.want(400, "PATCH", "/api/users/1", admTok, map[string]any{"disabled": true})
	c.want(400, "DELETE", "/api/users/1", admTok, nil)

	// admin gets no API key, password change is checked
	c.want(400, "POST", "/api/users/1/apikey", admTok, nil)
	c.want(403, "POST", "/api/me/password", admTok, map[string]any{"old": "nope", "new": "newpassword"})
	pw := c.want(200, "POST", "/api/me/password", admTok, map[string]any{"old": "password1", "new": "newpassword"})
	c.want(401, "GET", "/api/me", admTok, nil) // old token revoked
	admTok = pw["token"].(string)
	c.want(200, "GET", "/api/me", admTok, nil)

	// DNS rebinding: foreign Host header is refused
	req, _ := http.NewRequest("GET", srv.URL+"/api/info", nil)
	req.Host = "evil.example.com"
	if res, _ := http.DefaultClient.Do(req); res.StatusCode != 421 {
		t.Fatal("host guard", res.StatusCode)
	}

	// dashboard is served with a strict CSP
	res, err := http.Get(srv.URL + "/")
	if err != nil || res.StatusCode != 200 || !strings.Contains(res.Header.Get("Content-Security-Policy"), "script-src 'self'") {
		t.Fatal("dashboard", err, res)
	}
	res.Body.Close()

	// key revoke
	c.want(200, "DELETE", "/api/users/4/apikey", admTok, nil)
	c.want(401, "GET", "/api/me", botKey, nil)

	// persistence
	st2, _ := openStore(st.path)
	if len(st2.db.Users) != 4 || !st2.hasAdmin() {
		t.Fatal("not persisted")
	}
}

func TestNumbers(t *testing.T) {
	for n, ok := range map[string]bool{"192.168.0.1": true, "192.168.255.255": true, "192.168.256.1": false, "192.168.01.1": false, "10.0.0.1": false, "192.168.1": false} {
		if validNumber(n) != ok {
			t.Error(n)
		}
	}
}

func TestTURN(t *testing.T) {
	srv, err := startTURN("127.0.0.1", "127.0.0.1", 34781, "s3cret")
	if err != nil {
		t.Fatal(err)
	}
	defer srv.Close()
	user, pass, _ := turn.GenerateLongTermTURNRESTCredentials("s3cret", "192.168.0.2", time.Minute)
	pc, _ := net.ListenPacket("udp4", "127.0.0.1:0")
	cl, err := turn.NewClient(&turn.ClientConfig{STUNServerAddr: "127.0.0.1:34781", TURNServerAddr: "127.0.0.1:34781", Conn: pc, Username: user, Password: pass, Realm: "phoneipnumber"})
	if err != nil {
		t.Fatal(err)
	}
	defer cl.Close()
	cl.Listen()
	relay, err := cl.Allocate()
	if err != nil {
		t.Fatal("allocate:", err)
	}
	defer relay.Close()
	// peers outside the server's own relay address are refused (no UDP to LAN/localhost services)
	if _, err := relay.WriteTo([]byte("x"), &net.UDPAddr{IP: net.ParseIP("10.9.9.9"), Port: 9}); err == nil {
		t.Fatal("permission to foreign peer must fail")
	}
	if _, err := relay.WriteTo([]byte("x"), &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: 49170}); err != nil {
		t.Fatal("permission to own relay must work:", err)
	}
}

func TestCertStable(t *testing.T) {
	dir := t.TempDir()
	_, fp1, err := loadOrCreateCert(dir)
	if err != nil {
		t.Fatal(err)
	}
	_, fp2, _ := loadOrCreateCert(dir)
	if fp1 != fp2 || len(fp1) != 79 { // 16 groups of 4 hex + 15 spaces
		t.Fatal("fingerprint must survive restarts", fp1, fp2)
	}
}
