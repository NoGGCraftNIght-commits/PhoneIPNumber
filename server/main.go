// PhoneIPNumber server: accounts, numbers (192.168.x.x), WebRTC signaling and TURN relay.
// Meant to listen only on the host's Tailscale address.
package main

import (
	"crypto/rand"
	"crypto/tls"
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

// version is set by CI: -ldflags "-X main.version=1.0.N"
var version = "dev"

func main() {
	ip := flag.String("ip", "", "main address (default: Tailscale 100.x, else first LAN IPv4)")
	port := flag.Int("port", 8080, "plain HTTP port, only on a Tailscale address")
	tlsPort := flag.Int("tls-port", 8443, "HTTPS port on all interfaces for LAN/public access (0 = off)")
	turnPort := flag.Int("turn-port", 3478, "TURN UDP port")
	dataDir := flag.String("data", "./data", "data directory")
	showVersion := flag.Bool("version", false, "print version and exit")
	flag.Parse()
	if *showVersion {
		fmt.Println(version)
		return
	}

	if *ip == "" {
		*ip = tailscaleIP()
	}
	if *ip == "" {
		*ip = lanIP()
		log.Printf("no Tailscale address found, using %s (HTTPS only)", *ip)
	}
	if *ip == "" {
		log.Fatal("no usable IPv4 address found, pass -ip")
	}
	if err := os.MkdirAll(*dataDir, 0o700); err != nil {
		log.Fatal(err)
	}
	st, err := openStore(filepath.Join(*dataDir, "db.json"))
	if err != nil {
		log.Fatal(err)
	}

	app := newApp(st, *ip, *turnPort)
	turnListen := *ip
	if *tlsPort > 0 {
		turnListen = "0.0.0.0" // LAN/public clients reach TURN on whatever address they use
	}
	turnSrv, err := startTURN(turnListen, *ip, *turnPort, app.turnSecret())
	if err != nil {
		log.Fatal("TURN: ", err)
	}
	defer turnSrv.Close()

	if !st.hasAdmin() {
		app.setupCode = randomCode()
		log.Printf("=== FIRST START ===")
		log.Printf("Setup code: %s", app.setupCode)
		log.Printf("Enter it in the Admin app or the web dashboard (port %d via Tailscale, %d via HTTPS).", *port, *tlsPort)
	}

	handler := app.routes()
	newServer := func(addr string) *http.Server {
		return &http.Server{Addr: addr, Handler: handler, ReadHeaderTimeout: 10 * time.Second, IdleTimeout: 120 * time.Second}
	}
	errc := make(chan error, 2)
	running := 0
	if *tlsPort > 0 {
		cert, fp, err := loadOrCreateCert(*dataDir)
		if err != nil {
			log.Fatal("TLS: ", err)
		}
		app.fingerprint = fp
		srv := newServer(net.JoinHostPort("0.0.0.0", strconv.Itoa(*tlsPort)))
		srv.TLSConfig = &tls.Config{Certificates: []tls.Certificate{cert}, MinVersion: tls.VersionTLS12}
		log.Printf("HTTPS on all interfaces, port %d. Fingerprint: %s", *tlsPort, fp)
		go func() { errc <- srv.ListenAndServeTLS("", "") }()
		running++
	}
	// Plain HTTP only inside Tailscale (WireGuard encrypts it); never on LAN/public.
	if isTailscale(*ip) {
		addr := net.JoinHostPort(*ip, strconv.Itoa(*port))
		log.Printf("HTTP on http://%s", addr)
		go func() { errc <- newServer(addr).ListenAndServe() }()
		running++
	}
	if running == 0 {
		log.Fatal("nothing to listen on: no Tailscale address and -tls-port 0")
	}
	log.Printf("PhoneIPNumber %s running (TURN udp %d)", version, *turnPort)
	log.Fatal(<-errc)
}

var cgnat = func() *net.IPNet { _, n, _ := net.ParseCIDR("100.64.0.0/10"); return n }()

func isTailscale(ip string) bool { p := net.ParseIP(ip); return p != nil && cgnat.Contains(p) }

// lanIP returns the first non-loopback IPv4 (used when Tailscale is not installed).
func lanIP() string {
	addrs, _ := net.InterfaceAddrs()
	for _, a := range addrs {
		if n, ok := a.(*net.IPNet); ok && n.IP.To4() != nil && !n.IP.IsLoopback() {
			return n.IP.String()
		}
	}
	return ""
}

// tailscaleIP returns the first IPv4 in the Tailscale CGNAT range 100.64.0.0/10.
func tailscaleIP() string {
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
