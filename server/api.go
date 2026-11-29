package main

import (
	"crypto/hmac"
	"crypto/sha256"
	"crypto/subtle"
	"embed"
	"encoding/base64"
	"encoding/json"
	"io/fs"
	"net"
	"net/http"
	"strconv"
	"strings"
	"sync"
	"time"
)

const tokenTTL = 30 * 24 * time.Hour

//go:embed web
var webFiles embed.FS

type app struct {
	st          *store
	ip          string
	turnPort    int
	hub         *hub
	setupCode   string // empty once an admin exists
	fingerprint string // TLS public-key fingerprint, empty if HTTPS is off

	rlMu  sync.Mutex
	fails map[string]*failCount
}

type failCount struct {
	n     int
	until time.Time
}

func newApp(st *store, ip string, turnPort int) *app {
	a := &app{st: st, ip: ip, turnPort: turnPort, fails: map[string]*failCount{}}
	a.hub = newHub(a)
	return a
}

func b64dec(s string) ([]byte, error) { return base64.RawURLEncoding.DecodeString(s) }

func (a *app) secret() []byte { b, _ := b64dec(a.st.db.Secret); return b }

// turnSecret is derived so the main secret never leaves this process.
func (a *app) turnSecret() string {
	m := hmac.New(sha256.New, a.secret())
	m.Write([]byte("turn"))
	return b64(m.Sum(nil))
}

func (a *app) routes() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("GET /api/info", a.info)
	mux.HandleFunc("POST /api/setup", a.setup)
	mux.HandleFunc("POST /api/login", a.login)
	mux.HandleFunc("GET /api/me", a.auth(false, a.me))
	mux.HandleFunc("POST /api/me/password", a.auth(false, a.changePassword))
	mux.HandleFunc("GET /api/ws", a.auth(false, a.hub.serve))
	mux.HandleFunc("GET /api/users", a.auth(true, a.listUsers))
	mux.HandleFunc("POST /api/users", a.auth(true, a.createUser))
	mux.HandleFunc("PATCH /api/users/{id}", a.auth(true, a.updateUser))
	mux.HandleFunc("DELETE /api/users/{id}", a.auth(true, a.deleteUser))
	mux.HandleFunc("POST /api/users/{id}/apikey", a.auth(true, a.newKey))
	mux.HandleFunc("DELETE /api/users/{id}/apikey", a.auth(true, a.revokeKey))
	web, _ := fs.Sub(webFiles, "web")
	mux.Handle("GET /", dashboardHeaders(http.FileServerFS(web)))
	return hostGuard(mux)
}

// dashboardHeaders: no inline/foreign scripts, no framing (clickjacking), no referrer leaks.
func dashboardHeaders(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		h := w.Header()
		h.Set("Content-Security-Policy", "default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; img-src 'self' data:; frame-ancestors 'none'; base-uri 'none'; form-action 'none'")
		h.Set("X-Content-Type-Options", "nosniff")
		h.Set("X-Frame-Options", "DENY")
		h.Set("Referrer-Policy", "no-referrer")
		h.Set("Cache-Control", "no-cache")
		next.ServeHTTP(w, r)
	})
}

// hostGuard blocks DNS-rebinding: a web page must not reach this API through its own domain.
// Only raw IPs, localhost and Tailscale MagicDNS names are accepted as Host.
func hostGuard(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		host := r.Host
		if h, _, err := net.SplitHostPort(host); err == nil {
			host = h
		}
		host = strings.ToLower(strings.Trim(host, "[]"))
		if net.ParseIP(host) == nil && host != "localhost" && !strings.HasSuffix(host, ".ts.net") {
			fail(w, 421, "unknown host")
			return
		}
		next.ServeHTTP(w, r)
	})
}

// ---------- helpers ----------

func writeJSON(w http.ResponseWriter, code int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(code)
	json.NewEncoder(w).Encode(v)
}

func fail(w http.ResponseWriter, code int, msg string) {
	writeJSON(w, code, map[string]string{"error": msg})
}

func readJSON(w http.ResponseWriter, r *http.Request, v any) bool {
	r.Body = http.MaxBytesReader(w, r.Body, 64<<10)
	if err := json.NewDecoder(r.Body).Decode(v); err != nil {
		fail(w, 400, "invalid JSON")
		return false
	}
	return true
}

func clientIP(r *http.Request) string {
	h, _, _ := net.SplitHostPort(r.RemoteAddr)
	return h
}

// ---------- brute-force protection: 5 fails per user / 20 per IP -> 15 min lock ----------

func (a *app) locked(keys ...string) bool {
	a.rlMu.Lock()
	defer a.rlMu.Unlock()
	for _, k := range keys {
		if f := a.fails[k]; f != nil && time.Now().Before(f.until) {
			return true
		}
	}
	return false
}

func (a *app) recordFail(keys ...string) {
	a.rlMu.Lock()
	defer a.rlMu.Unlock()
	if len(a.fails) > 10000 { // bound memory against random-username floods
		for k, f := range a.fails {
			if time.Now().After(f.until) {
				delete(a.fails, k)
			}
		}
	}
	for _, k := range keys {
		limit := 5
		if strings.HasPrefix(k, "ip:") {
			limit = 20
		}
		f := a.fails[k]
		if f == nil || (f.n >= limit && time.Now().After(f.until)) {
			f = &failCount{}
			a.fails[k] = f
		}
		f.n++
		if f.n >= limit {
			f.until = time.Now().Add(15 * time.Minute)
		}
	}
}

func (a *app) clearFail(keys ...string) {
	a.rlMu.Lock()
	defer a.rlMu.Unlock()
	for _, k := range keys {
		delete(a.fails, k)
	}
}

// ---------- tokens: "uid.ver.exp.sig", HMAC-SHA256 ----------

func (a *app) makeToken(u *User) string {
	body := strconv.FormatInt(u.ID, 10) + "." + strconv.Itoa(u.TokenVer) + "." + strconv.FormatInt(time.Now().Add(tokenTTL).Unix(), 10)
	m := hmac.New(sha256.New, a.secret())
	m.Write([]byte(body))
	return body + "." + b64(m.Sum(nil))
}

// userFromToken must be called with st.mu held.
func (a *app) userFromToken(tok string) *User {
	if strings.HasPrefix(tok, "pip_") {
		return a.st.byKey(tok)
	}
	p := strings.Split(tok, ".")
	if len(p) != 4 {
		return nil
	}
	m := hmac.New(sha256.New, a.secret())
	m.Write([]byte(p[0] + "." + p[1] + "." + p[2]))
	if subtle.ConstantTimeCompare([]byte(b64(m.Sum(nil))), []byte(p[3])) != 1 {
		return nil
	}
	id, _ := strconv.ParseInt(p[0], 10, 64)
	ver, _ := strconv.Atoi(p[1])
	exp, _ := strconv.ParseInt(p[2], 10, 64)
	u := a.st.byID(id)
	if u == nil || u.TokenVer != ver || exp < now() {
		return nil
	}
	return u
}

type authedHandler func(w http.ResponseWriter, r *http.Request, u *User)

func (a *app) auth(adminOnly bool, h authedHandler) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		tok, ok := strings.CutPrefix(r.Header.Get("Authorization"), "Bearer ")
		a.st.mu.Lock()
		var u *User
		if ok {
			u = a.userFromToken(tok)
		}
		var snapshot User
		if u != nil {
			snapshot = *u
		}
		a.st.mu.Unlock()
		switch {
		case u == nil:
			fail(w, 401, "not logged in")
		case snapshot.Disabled:
			fail(w, 403, "account disabled")
		case adminOnly && snapshot.Role != "admin":
			fail(w, 403, "admin only")
		default:
			h(w, r, &snapshot)
		}
	}
}

// ---------- public ----------

func (a *app) info(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, 200, map[string]any{"name": "PhoneIPNumber", "version": version, "setupRequired": !a.st.hasAdmin(), "tlsFingerprint": a.fingerprint})
}

type credentials struct {
	Username string `json:"username"`
	Password string `json:"password"`
	Code     string `json:"code"`
	Admin    bool   `json:"admin"` // set by the Admin app: reject non-admins
}

func (a *app) setup(w http.ResponseWriter, r *http.Request) {
	ip := "ip:" + clientIP(r)
	if a.locked(ip) {
		fail(w, 429, "too many attempts, wait 15 minutes")
		return
	}
	var c credentials
	if !readJSON(w, r, &c) {
		return
	}
	a.st.mu.Lock()
	defer a.st.mu.Unlock()
	if a.setupCode == "" {
		fail(w, 409, "server already set up")
		return
	}
	if subtle.ConstantTimeCompare([]byte(strings.ToUpper(strings.TrimSpace(c.Code))), []byte(a.setupCode)) != 1 {
		a.recordFail(ip)
		fail(w, 403, "wrong setup code")
		return
	}
	name := normName(c.Username)
	if !reUser.MatchString(name) {
		fail(w, 400, "username: 3-32 chars a-z 0-9 _ . -")
		return
	}
	if !validPassword(c.Password) {
		fail(w, 400, "password: at least 8 characters")
		return
	}
	u := &User{ID: a.st.db.NextID, Username: name, Number: "192.168.0.1", Role: "admin", PassHash: hashPassword(c.Password), Created: now()}
	a.st.db.NextID++
	a.st.db.Users = append(a.st.db.Users, u)
	if err := a.st.saveLocked(); err != nil {
		fail(w, 500, "could not save")
		return
	}
	a.setupCode = ""
	writeJSON(w, 200, map[string]any{"token": a.makeToken(u), "user": u.view()})
}

func (a *app) login(w http.ResponseWriter, r *http.Request) {
	var c credentials
	if !readJSON(w, r, &c) {
		return
	}
	name := normName(c.Username)
	keys := []string{"ip:" + clientIP(r), "user:" + name}
	if a.locked(keys...) {
		fail(w, 429, "too many attempts, wait 15 minutes")
		return
	}
	a.st.mu.Lock()
	u := a.st.byName(name)
	var hash string
	if u != nil {
		hash = u.PassHash
	}
	a.st.mu.Unlock()
	hasPass := hash != ""
	if !hasPass {
		hash = dummyHash // bots have no password; also hides which usernames exist
	}
	if !checkPassword(hash, c.Password) || !hasPass {
		a.recordFail(keys...)
		fail(w, 401, "wrong username or password")
		return
	}
	a.clearFail(keys...)
	a.st.mu.Lock()
	defer a.st.mu.Unlock()
	switch {
	case u.Disabled:
		fail(w, 403, "account disabled")
	case c.Admin && u.Role != "admin":
		fail(w, 403, "this app is only for the server admin")
	default:
		writeJSON(w, 200, map[string]any{"token": a.makeToken(u), "user": u.view()})
	}
}

// ---------- logged in ----------

func (a *app) me(w http.ResponseWriter, r *http.Request, u *User) { writeJSON(w, 200, u.view()) }

func (a *app) changePassword(w http.ResponseWriter, r *http.Request, u *User) {
	var body struct{ Old, New string }
	if !readJSON(w, r, &body) {
		return
	}
	if !validPassword(body.New) {
		fail(w, 400, "password: at least 8 characters")
		return
	}
	key := "user:" + u.Username
	if a.locked(key) {
		fail(w, 429, "too many attempts, wait 15 minutes")
		return
	}
	if u.PassHash == "" || !checkPassword(u.PassHash, body.Old) {
		a.recordFail(key)
		fail(w, 403, "old password wrong")
		return
	}
	newHash := hashPassword(body.New)
	a.st.mu.Lock()
	defer a.st.mu.Unlock()
	cur := a.st.byID(u.ID)
	if cur == nil || cur.PassHash != u.PassHash { // changed meanwhile
		fail(w, 409, "account changed, try again")
		return
	}
	cur.PassHash = newHash
	cur.TokenVer++ // logs out other devices
	if err := a.st.saveLocked(); err != nil {
		fail(w, 500, "could not save")
		return
	}
	writeJSON(w, 200, map[string]any{"token": a.makeToken(cur)})
}

// ---------- admin ----------

func (a *app) listUsers(w http.ResponseWriter, r *http.Request, _ *User) {
	a.st.mu.Lock()
	defer a.st.mu.Unlock()
	out := make([]map[string]any, 0, len(a.st.db.Users))
	for _, u := range a.st.db.Users {
		out = append(out, map[string]any{"user": u.view(), "online": a.hub.online(u.Number)})
	}
	writeJSON(w, 200, out)
}

type userInput struct {
	Username *string `json:"username"`
	Password *string `json:"password"`
	Number   *string `json:"number"`
	Role     *string `json:"role"`
	Disabled *bool   `json:"disabled"`
}

func (a *app) createUser(w http.ResponseWriter, r *http.Request, _ *User) {
	var in userInput
	if !readJSON(w, r, &in) {
		return
	}
	a.st.mu.Lock()
	defer a.st.mu.Unlock()
	role := "user"
	if in.Role != nil {
		role = *in.Role
	}
	if role != "user" && role != "bot" {
		fail(w, 400, "role must be user or bot")
		return
	}
	if in.Username == nil {
		fail(w, 400, "username required")
		return
	}
	u := &User{ID: a.st.db.NextID, Role: role, Created: now()}
	if msg := a.apply(u, in, true); msg != "" {
		fail(w, 400, msg)
		return
	}
	if role == "user" && u.PassHash == "" {
		fail(w, 400, "password required for users")
		return
	}
	if u.Number == "" {
		n, err := a.st.nextFreeNumber()
		if err != nil {
			fail(w, 409, err.Error())
			return
		}
		u.Number = n
	}
	key := ""
	if role == "bot" {
		key = newAPIKey()
		u.KeyHash = sha256Hex(key)
	}
	a.st.db.NextID++
	a.st.db.Users = append(a.st.db.Users, u)
	if err := a.st.saveLocked(); err != nil {
		fail(w, 500, "could not save")
		return
	}
	writeJSON(w, 201, map[string]any{"user": u.view(), "apiKey": key})
}

// apply validates and copies input fields onto u. Caller holds st.mu.
func (a *app) apply(u *User, in userInput, creating bool) string {
	if in.Username != nil {
		name := normName(*in.Username)
		if !reUser.MatchString(name) {
			return "username: 3-32 chars a-z 0-9 _ . -"
		}
		if o := a.st.byName(name); o != nil && o != u {
			return "username taken"
		}
		u.Username = name
	}
	if in.Number != nil && *in.Number != "" {
		if !validNumber(*in.Number) {
			return "number must be 192.168.x.x (0-255)"
		}
		if o := a.st.byNumber(*in.Number); o != nil && o != u {
			return "number taken by " + o.Username
		}
		u.Number = *in.Number
	}
	if in.Password != nil && *in.Password != "" {
		if !validPassword(*in.Password) {
			return "password: at least 8 characters"
		}
		u.PassHash = hashPassword(*in.Password)
		if !creating {
			u.TokenVer++
		}
	}
	if in.Disabled != nil {
		if u.Role == "admin" && *in.Disabled {
			return "cannot disable the admin"
		}
		u.Disabled = *in.Disabled
	}
	return ""
}

func (a *app) target(w http.ResponseWriter, r *http.Request) *User {
	id, _ := strconv.ParseInt(r.PathValue("id"), 10, 64)
	u := a.st.byID(id)
	if u == nil {
		fail(w, 404, "user not found")
	}
	return u
}

func (a *app) updateUser(w http.ResponseWriter, r *http.Request, _ *User) {
	var in userInput
	if !readJSON(w, r, &in) {
		return
	}
	if in.Role != nil {
		fail(w, 400, "role cannot be changed")
		return
	}
	a.st.mu.Lock()
	defer a.st.mu.Unlock()
	u := a.target(w, r)
	if u == nil {
		return
	}
	oldNumber, oldVer := u.Number, u.TokenVer
	cp := *u
	if msg := a.apply(&cp, in, false); msg != "" {
		fail(w, 400, msg)
		return
	}
	*u = cp
	if err := a.st.saveLocked(); err != nil {
		fail(w, 500, "could not save")
		return
	}
	if u.Disabled || u.Number != oldNumber || u.TokenVer != oldVer {
		a.hub.kick(oldNumber)
	}
	writeJSON(w, 200, u.view())
}

func (a *app) deleteUser(w http.ResponseWriter, r *http.Request, _ *User) {
	a.st.mu.Lock()
	defer a.st.mu.Unlock()
	u := a.target(w, r)
	if u == nil {
		return
	}
	if u.Role == "admin" {
		fail(w, 400, "cannot delete the admin")
		return
	}
	users := a.st.db.Users[:0]
	for _, x := range a.st.db.Users {
		if x != u {
			users = append(users, x)
		}
	}
	a.st.db.Users = users
	if err := a.st.saveLocked(); err != nil {
		fail(w, 500, "could not save")
		return
	}
	a.hub.kick(u.Number)
	writeJSON(w, 200, map[string]bool{"ok": true})
}

func (a *app) newKey(w http.ResponseWriter, r *http.Request, _ *User) {
	a.st.mu.Lock()
	defer a.st.mu.Unlock()
	u := a.target(w, r)
	if u == nil {
		return
	}
	if u.Role == "admin" {
		fail(w, 400, "no API key for the admin account") // a non-expiring admin credential is too risky
		return
	}
	key := newAPIKey()
	u.KeyHash = sha256Hex(key)
	if err := a.st.saveLocked(); err != nil {
		fail(w, 500, "could not save")
		return
	}
	a.hub.kick(u.Number) // a bot on the old key must reconnect
	writeJSON(w, 200, map[string]string{"apiKey": key})
}

func (a *app) revokeKey(w http.ResponseWriter, r *http.Request, _ *User) {
	a.st.mu.Lock()
	defer a.st.mu.Unlock()
	u := a.target(w, r)
	if u == nil {
		return
	}
	u.KeyHash = ""
	if err := a.st.saveLocked(); err != nil {
		fail(w, 500, "could not save")
		return
	}
	a.hub.kick(u.Number)
	writeJSON(w, 200, map[string]bool{"ok": true})
}
