// PhoneIPNumber server: accounts, numbers (192.168.x.x), WebRTC signaling and TURN relay.
// Meant to listen only on the host's Tailscale address.
package main

import (
	"crypto/rand"
	"encoding/base64"
	"flag"
	"fmt"
	"log"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"strconv"
	"time"
)

const version = "1.0.0"

func main() {
	ip := flag.String("ip", "", "address to listen on (default: auto-detect Tailscale 100.x address)")
	port := flag.Int("port", 8080, "HTTP/WebSocket port")
	turnPort := flag.Int("turn-port", 3478, "TURN UDP port")
	dataDir := flag.String("data", "./data", "data directory")
	flag.Parse()

	if *ip == "" {
		*ip = tailscaleIP()
		if *ip == "" {
			log.Fatal("no Tailscale address (100.64.0.0/10) found. Start Tailscale first or pass -ip")
		}
	}
	if err := os.MkdirAll(*dataDir, 0o700); err != nil {
		log.Fatal(err)
	}
	st, err := openStore(filepath.Join(*dataDir, "db.json"))
	if err != nil {
		log.Fatal(err)
	}

	app := newApp(st, *ip, *turnPort)
	turnSrv, err := startTURN(*ip, *turnPort, app.turnSecret())
	if err != nil {
		log.Fatal("TURN: ", err)
	}
	defer turnSrv.Close()

	if !st.hasAdmin() {
		app.setupCode = randomCode()
		log.Printf("=== FIRST START ===")
		log.Printf("Setup code: %s", app.setupCode)
		log.Printf("Open the Admin app, enter server %s:%d and this code.", *ip, *port)
	}

	addr := net.JoinHostPort(*ip, strconv.Itoa(*port))
	srv := &http.Server{
		Addr:              addr,
		Handler:           app.routes(),
		ReadHeaderTimeout: 10 * time.Second,
		IdleTimeout:       120 * time.Second,
	}
	log.Printf("PhoneIPNumber %s listening on http://%s (TURN udp %d)", version, addr, *turnPort)
	log.Fatal(srv.ListenAndServe())
}

// tailscaleIP returns the first IPv4 in the Tailscale CGNAT range 100.64.0.0/10.
func tailscaleIP() string {
	_, cgnat, _ := net.ParseCIDR("100.64.0.0/10")
	addrs, _ := net.InterfaceAddrs()
	for _, a := range addrs {
		if n, ok := a.(*net.IPNet); ok && n.IP.To4() != nil && cgnat.Contains(n.IP) {
			return n.IP.String()
		}
	}
	return ""
}

func randomBytes(n int) []byte {
	b := make([]byte, n)
	if _, err := rand.Read(b); err != nil {
		panic(err)
	}
	return b
}

// randomCode: 10 chars base32 without ambiguous padding, ~50 bits.
func randomCode() string {
	const alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
	b := randomBytes(10)
	for i := range b {
		b[i] = alphabet[int(b[i])%len(alphabet)]
	}
	return fmt.Sprintf("%s-%s", b[:5], b[5:])
}

func b64(b []byte) string { return base64.RawURLEncoding.EncodeToString(b) }
