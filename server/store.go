package main

import (
	"crypto/sha256"
	"crypto/subtle"
	"encoding/hex"
	"encoding/json"
	"errors"
	"os"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"time"

	"golang.org/x/crypto/argon2"
)

type User struct {
	ID       int64  `json:"id"`
	Username string `json:"username"`
	Number   string `json:"number"`
	Role     string `json:"role"` // admin | user | bot
	PassHash string `json:"passHash,omitempty"`
	KeyHash  string `json:"keyHash,omitempty"`
	Disabled bool   `json:"disabled"`
	TokenVer int    `json:"tokenVer"`
	Created  int64  `json:"created"`
}

// Public view sent to clients (never hashes).
type UserView struct {
	ID       int64  `json:"id"`
	Username string `json:"username"`
	Number   string `json:"number"`
	Role     string `json:"role"`
	Disabled bool   `json:"disabled"`
	HasKey   bool   `json:"hasApiKey"`
	Created  int64  `json:"created"`
}

func (u *User) view() UserView {
	return UserView{u.ID, u.Username, u.Number, u.Role, u.Disabled, u.KeyHash != "", u.Created}
}

type dbFile struct {
	Secret string  `json:"secret"`
	NextID int64   `json:"nextId"`
	Users  []*User `json:"users"`
}

// shortcut: whole DB is one JSON file rewritten on change, fine for hundreds of users; switch to SQLite beyond that.
type store struct {
	mu   sync.Mutex
	path string
	db   dbFile
}

func openStore(path string) (*store, error) {
	s := &store{path: path}
	data, err := os.ReadFile(path)
	if errors.Is(err, os.ErrNotExist) {
		s.db = dbFile{Secret: b64(randomBytes(32)), NextID: 1}
		return s, s.saveLocked()
	}
	if err != nil {
		return nil, err
	}
	return s, json.Unmarshal(data, &s.db)
}

// saveLocked writes atomically (temp file + rename) so a crash never leaves a half-written DB.
func (s *store) saveLocked() error {
	data, err := json.MarshalIndent(s.db, "", "  ")
	if err != nil {
		return err
	}
	tmp := s.path + ".tmp"
	f, err := os.OpenFile(tmp, os.O_WRONLY|os.O_CREATE|os.O_TRUNC, 0o600)
	if err != nil {
		return err
	}
	_, err = f.Write(data)
	if err == nil {
		err = f.Sync() // survive power loss
	}
	if cerr := f.Close(); err == nil {
		err = cerr
	}
	if err != nil {
		return err
	}
	return os.Rename(tmp, s.path)
}

func (s *store) hasAdmin() bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	for _, u := range s.db.Users {
		if u.Role == "admin" {
			return true
		}
	}
	return false
}

func (s *store) byID(id int64) *User {
	for _, u := range s.db.Users {
		if u.ID == id {
			return u
		}
	}
	return nil
}

func (s *store) byName(name string) *User {
	for _, u := range s.db.Users {
		if u.Username == name {
			return u
		}
	}
	return nil
}

func (s *store) byNumber(num string) *User {
	for _, u := range s.db.Users {
		if u.Number == num {
			return u
		}
	}
	return nil
}

func (s *store) byKey(key string) *User {
	h := sha256Hex(key)
	for _, u := range s.db.Users {
		if u.KeyHash != "" && subtle.ConstantTimeCompare([]byte(u.KeyHash), []byte(h)) == 1 {
			return u
		}
	}
	return nil
}

// nextFreeNumber walks 192.168.0.1 .. 192.168.255.254.
func (s *store) nextFreeNumber() (string, error) {
	for i := 1; i < 256*256-1; i++ {
		n := "192.168." + strconv.Itoa(i/256) + "." + strconv.Itoa(i%256)
		if s.byNumber(n) == nil {
			return n, nil
		}
	}
	return "", errors.New("no free numbers")
}

var (
	reUser   = regexp.MustCompile(`^[a-z0-9_.-]{3,32}$`)
	reNumber = regexp.MustCompile(`^192\.168\.(\d{1,3})\.(\d{1,3})$`)
)

func normName(s string) string { return strings.ToLower(strings.TrimSpace(s)) }

func validNumber(n string) bool {
	m := reNumber.FindStringSubmatch(n)
	if m == nil {
		return false
	}
	for _, p := range m[1:] {
		v, _ := strconv.Atoi(p)
		if v > 255 || (len(p) > 1 && p[0] == '0') {
			return false
		}
	}
	return true
}

func validPassword(p string) bool { return len(p) >= 8 && len(p) <= 256 }

// Argon2id, OWASP minimum profile (19 MiB, t=2, p=1) to stay light on small servers.
const argonMem, argonTime, argonThreads, argonLen = 19 * 1024, 2, 1, 32

func hashPassword(p string) string {
	salt := randomBytes(16)
	h := argon2.IDKey([]byte(p), salt, argonTime, argonMem, argonThreads, argonLen)
	return "argon2id$" + b64(salt) + "$" + b64(h)
}

func checkPassword(stored, p string) bool {
	parts := strings.Split(stored, "$")
	if len(parts) != 3 || parts[0] != "argon2id" {
		return false
	}
	salt, err1 := b64dec(parts[1])
	want, err2 := b64dec(parts[2])
	if err1 != nil || err2 != nil {
		return false
	}
	got := argon2.IDKey([]byte(p), salt, argonTime, argonMem, argonThreads, argonLen)
	return subtle.ConstantTimeCompare(got, want) == 1
}

// dummyHash keeps login timing equal for unknown usernames.
var dummyHash = hashPassword("dummy-password-for-timing")

func sha256Hex(s string) string {
	h := sha256.Sum256([]byte(s))
	return hex.EncodeToString(h[:])
}

func newAPIKey() string { return "pip_" + b64(randomBytes(32)) }

func now() int64 { return time.Now().Unix() }
