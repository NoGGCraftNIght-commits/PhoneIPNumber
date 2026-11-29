# PhoneIPNumber – Developer-Handbuch

Private Telefonie für einen geschlossenen Kreis. Jede „Telefonnummer“ ist eine Adresse im Format `192.168.x.x`. Sie ist nur eine Kennung, keine echte Netzwerkadresse. Der Server läuft bei dir und ist nur über Tailscale erreichbar.

## Aufbau

```
Handy/Browser ──Tailscale──────▶ :8080  HTTP   (nur auf der Tailscale-IP, WireGuard verschlüsselt)
Handy/Browser ──Heimnetz/Internet▶ :8443  HTTPS  (alle Netzwerkkarten, Schlüssel-Pinning)
                                 :3478  UDP    TURN-Relay (verschlüsselte Audiopakete)
Auf beiden Ports: API, WebSocket /api/ws, Web-Dashboard unter /
```

| Teil | Pfad | Technik |
|---|---|---|
| Server | `server/` | Go, eine Programmdatei, ~7 MB, keine Datenbank-Software nötig |
| Apps | `android/` | Kotlin + Jetpack Compose, WebRTC (`stream-webrtc-android`), OkHttp |
| Dashboard | `server/web/` | Admin-Weboberfläche, steckt in der Programmdatei |
| Deploy | `deploy/` | `install.sh`, `update.sh` und systemd-Unit für Debian |
| CI | `.github/workflows/build.yml` | Tests, Server-Builds, beide APKs, Release |
| Infoseite | `docs/index.html` | Statische Seite für GitHub Pages (Ordner `/docs`) |

Die beiden APKs entstehen aus demselben Code (Gradle-Flavors):

- `user` → **PhoneIPNumber** (`de.phoneipnumber`), türkis
- `admin` → **PhoneIPNumber Admin** (`de.phoneipnumber.admin`), violett. Nur das Admin-Konto kann sich anmelden.

## Sicherheit

1. **Netz:** Der Server lauscht nur auf seiner Tailscale-IP (`100.64.0.0/10`), aus dem Internet ist er nicht erreichbar. Alles läuft durch WireGuard.
2. **Gespräche:** WebRTC mit DTLS-SRTP, Ende-zu-Ende verschlüsselt. Der TURN-Server leitet nur verschlüsselte Pakete weiter und kann nicht mithören. Die Apps nutzen ausschließlich das Relay (`iceTransportsType = RELAY`), so sieht kein Gegenüber die echte IP des anderen.
3. **Sicherheitscode:** Beide Apps bilden aus den zwei DTLS-Fingerprints einen 6-stelligen Code. Ist er bei beiden gleich, sitzt niemand dazwischen.
4. **Passwörter:** Argon2id (19 MiB, t=2, p=1), Salt pro Passwort.
5. **Brute-Force:** 5 Fehlversuche pro Benutzer oder 20 pro IP sperren für 15 Minuten. Gilt für Login und Einrichtung.
6. **Sitzungen:** HMAC-signierte Token, 30 Tage gültig. Passwort ändern, Sperren oder Löschen macht alte Token sofort ungültig und trennt die Live-Verbindung.
7. **API-Keys:** `pip_` + 32 Zufallsbytes. Gespeichert wird nur der SHA-256-Hash. Der Key wird einmal angezeigt. Das Admin-Konto bekommt bewusst keinen Key, weil ein nie ablaufender Admin-Schlüssel zu riskant ist.
8. **Admin:** Es gibt genau ein Admin-Konto. Admin-Rechte prüft der Server bei jedem Request; die App blendet nur aus.
9. **Erste Einrichtung:** Beim ersten Start erzeugt der Server einen Einrichtungscode (~50 Bit) und schreibt ihn ins Log. Ohne den Code kann niemand im Tailnet den Server übernehmen.
10. **Speicher:** Der Server speichert keine Gesprächsinhalte und keine Anruflisten. `db.json` wird atomar und mit `fsync` geschrieben.
11. **TURN:** Das Relay leitet nur zwischen eigenen Relay-Adressen weiter. Niemand kann darüber UDP an `localhost` oder das LAN des Servers schicken. Die Zugangsdaten werden alle 6 Stunden erneuert.
12. **DNS-Rebinding:** Der Server akzeptiert als `Host` nur IP-Adressen, `localhost` und `*.ts.net`. Eine fremde Webseite kommt so nicht an die API.
13. **App:**
    - Den Sperrbildschirm überdeckt die App nur während eines Anrufs.
    - Annehmen geht nur über eine interne, nicht exportierte Komponente. Andere Apps können keinen Anruf annehmen.
    - Die Admin-App blockiert Screenshots (`FLAG_SECURE`). Kopierte Passwörter und Keys sind in der Zwischenablage als sensibel markiert.
    - Die App spricht nur mit Tailscale-Adressen.

## Server einrichten (Debian-Container)

**LXC (z. B. Proxmox):** Tailscale braucht `/dev/net/tun`. Füge in der Container-Konfiguration auf dem Host hinzu:

```
lxc.cgroup2.devices.allow: c 10:200 rwm
lxc.mount.entry: /dev/net/tun dev/net/tun none bind,create=file
```

Dann im Container:

```bash
apt update && apt install -y curl
curl -fsSL https://tailscale.com/install.sh | sh
tailscale up
```

Lade aus dem neuesten Release diese vier Dateien in einen Ordner im Container:

- `phoneipnumber-server-linux-amd64` (Raspberry Pi: `-arm64`)
- `install.sh`
- `update.sh`
- `phoneipnumber.service`

Dann:

```bash
sh install.sh
```

Das Skript zeigt am Ende den **Einrichtungscode**. Später findest du ihn so:

```bash
journalctl -u phoneipnumber | grep Setup | tail -1
```

Ohne systemd (z. B. Docker mit `network_mode: host` und Tailscale auf dem Host) startest du das Programm direkt:

```bash
./phoneipnumber-server-linux-amd64 -data /data
```

### Server-Optionen

| Flag | Standard | Bedeutung |
|---|---|---|
| `-ip` | automatisch | Hauptadresse. Standard: Tailscale-IP (100.64/10), sonst die erste LAN-IPv4 |
| `-port` | `8080` | Unverschlüsseltes HTTP, nur auf einer Tailscale-IP |
| `-tls-port` | `8443` | HTTPS auf allen Netzwerkkarten für Heimnetz und Internet. `0` schaltet es ab |
| `-turn-port` | `3478` | TURN über UDP. Relay-Ports: `49160–49200/udp` |
| `-data` | `./data` | Ordner für `db.json` |

## Admin-App: Ablauf

1. Tailscale auf dem Handy einschalten.
2. Admin-App öffnen und die Server-Adresse eingeben, z. B. `100.101.102.103` oder `server.tailXXXX.ts.net` (Tailscale) oder `192.168.1.50` (Heimnetz). Statt der App geht auch das Web-Dashboard.
3. Einrichtungscode, Benutzername und Passwort eingeben. Du bekommst die Nummer `192.168.0.1`.
4. Im Tab **Konten** auf **+ Konto** tippen. Wähle Person oder Bot, das Passwort wird automatisch erzeugt, die Nummer ist optional.
5. Gib der Person Server-Adresse, Benutzername und Passwort. Sie installiert die normale **PhoneIPNumber**-App.

## Web-Dashboard

Im Browser kannst du dasselbe wie in der Admin-App, nur ohne Anrufe:

- **Über Tailscale:** `http://<tailscale-ip>:8080`
- **Im Heimnetz:** `https://192.168.1.50:8443`. Der Browser warnt beim ersten Mal, weil das Zertifikat selbst signiert ist. Vergleiche vorher den Fingerprint (siehe unten).

Angemeldet wird nur mit dem Admin-Konto. Beim ersten Start kannst du den Server auch direkt im Dashboard einrichten. Die Sitzung endet, wenn du den Tab schließt.

## Ohne Tailscale: Heimnetz oder öffentliche IP

Die Apps verbinden sich auch mit `192.168.1.50` oder einer öffentlichen IP. Dann läuft alles über HTTPS (Port `8443`) mit **Schlüssel-Pinning**:

1. Beim ersten Verbinden zeigt die App den Schlüssel-Fingerprint des Servers.
2. Vergleiche ihn mit dem Server:
   ```bash
   journalctl -u phoneipnumber | grep Fingerprint | tail -1
   ```
   Er steht auch im Web-Dashboard unten.
3. Nur wenn beide gleich sind, auf „Stimmt überein“ tippen. Danach akzeptiert die App nur noch genau diesen Server. Ein Angreifer im WLAN kann sich nicht dazwischenschalten.

Zertifikat und Schlüssel liegen in `/var/lib/phoneipnumber/tls.crt` und `tls.key` und bleiben bei Updates erhalten. Löschst du sie, bekommt der Server einen neuen Schlüssel und alle Apps müssen sich neu verbinden.

**Öffentliche IP:** Im Router zwei Weiterleitungen auf den Server anlegen:

- TCP `8443`
- UDP `3478`

Der Server ist dann aus dem Internet erreichbar. Er ist zwar mit Login, Sperre nach Fehlversuchen und Pinning geschützt, trotzdem bleibt Tailscale die sicherere Wahl. DNS-Namen gehen außer `*.ts.net` nicht, nimm die IP.

## Updates

**Server** (Daten bleiben erhalten: Konten, Nummern, Keys, Zertifikat):

```bash
phoneipnumber-update
```

Das Skript macht Folgendes:

1. Lädt das neueste Release und prüft die SHA-256-Prüfsummen.
2. Sichert `db.json` als `db.json.bak-<alte-version>`.
3. Tauscht die Programmdatei aus.
4. Startet den Server neu. Startet die neue Version nicht, stellt es die alte automatisch wieder her.

Einmalig für Server, die vor `update.sh` installiert wurden:

```bash
curl -fsSLO https://github.com/NoGGCraftNIght-commits/PhoneIPNumber/releases/latest/download/update.sh && sh update.sh
```

**Apps:** Beim Start sucht die App auf GitHub nach einer neuen Version. Ein Hinweis erscheint im Telefon-Tab, manuell geht es unter Profil → „Nach Updates suchen“. Android installiert ein Update nur, wenn es mit demselben Key signiert ist (siehe „Signatur“). Ohne eigenen Key lehnt Android das Update ab, dann die alte App einmal deinstallieren.

## Andere Leute ins Tailnet holen

- **Familie/eigene Geräte:** ins selbe Tailnet einladen.
- **Freunde mit eigenem Tailscale-Konto:** Tailscale-Admin-Konsole → Machines → Server → **Share**. Sie sehen dann nur den Server, nicht deine anderen Geräte. Weil alle Gespräche über das Relay des Servers laufen, funktioniert das ohne weitere Einstellungen.

## HTTP-API

Basis: `http://<tailscale-ip>:8080`. Authentifizierung per Header `Authorization: Bearer <token-oder-api-key>`. Bodies sind JSON. Fehler kommen als `{"error":"..."}`.

| Methode | Pfad | Wer | Body → Antwort |
|---|---|---|---|
| GET | `/api/info` | alle | → `{name, version, setupRequired}` |
| POST | `/api/setup` | einmalig | `{code, username, password}` → `{token, user}` |
| POST | `/api/login` | alle | `{username, password, admin?}` → `{token, user}`. Mit `admin:true` werden Nicht-Admins abgelehnt |
| GET | `/api/me` | angemeldet | → `user` |
| POST | `/api/me/password` | angemeldet | `{old, new}` → `{token}` |
| GET | `/api/ws` | angemeldet | WebSocket-Signaling (siehe unten) |
| GET | `/api/users` | Admin | → `[{user, online}]` |
| POST | `/api/users` | Admin | `{username, role: "user"\|"bot", password?, number?}` → `{user, apiKey}`. Bots bekommen sofort einen Key |
| PATCH | `/api/users/{id}` | Admin | `{username?, number?, password?, disabled?}` → `user` |
| DELETE | `/api/users/{id}` | Admin | → `{ok}` |
| POST | `/api/users/{id}/apikey` | Admin | → `{apiKey}`. Ersetzt den alten Key |
| DELETE | `/api/users/{id}/apikey` | Admin | → `{ok}` |

Ein `user` sieht so aus: `{id, username, number, role, disabled, hasApiKey, created}`.

## Signaling-Protokoll (für eigene Bots)

Verbinde den WebSocket `ws://<ip>:8080/api/ws` mit dem Header `Authorization: Bearer pip_...`. Sende **keinen** `Origin`-Header, Browser-Verbindungen lehnt der Server ab.

Der Server schickt zuerst:

```json
{"type":"hello","number":"192.168.0.5","username":"bot1",
 "ice":[{"urls":["turn:100.x.y.z:3478?transport=udp"],"username":"...","credential":"..."}]}
```

Die `ice`-Server nimmst du für deine `RTCPeerConnection` mit `iceTransportPolicy: "relay"`. Die TURN-Zugangsdaten gelten 24 Stunden; nach einem Reconnect bekommst du neue.

Nachrichten schickst du mit `to`. Der Server ersetzt `to` durch das geprüfte `from` und `fromName` und leitet weiter:

| type | Richtung | Felder |
|---|---|---|
| `call` | Anrufer → Ziel | `callId`, `sdp` (Offer mit allen Kandidaten) |
| `answer` | Ziel → Anrufer | `callId`, `sdp` |
| `ice` | beide | `callId`, `candidate` (optional, die Apps nutzen kein Trickle-ICE) |
| `reject` / `busy` / `hangup` | beide | `callId` |
| `unavailable` | Server → Anrufer | Ziel offline oder unbekannt |
| `ping` → `pong` | Client ↔ Server | Keepalive (zusätzlich zu WebSocket-Pings alle 25 s) |

Pro Nummer gilt nur eine Verbindung. Meldet sich dieselbe Nummer neu an, schließt der Server die alte mit Code `4001`.

## Daten und Backup

Alles liegt in `/var/lib/phoneipnumber/db.json` (Rechte `0600`). Die Datei enthält den Server-Secret und alle Hashes.

```bash
systemctl stop phoneipnumber
cp /var/lib/phoneipnumber/db.json ~/pip-backup.json
systemctl start phoneipnumber
```

Löschst du die Datei, startet der Server leer neu und zeigt einen neuen Einrichtungscode.

## Bauen

- **Server lokal:** `cd server && go test ./... && go build -o phoneipnumber .`
- **APKs:** baut GitHub Actions bei jedem Push und legt sie mit den Server-Dateien als Release `v1.0.<run>` ab.
- **Lokal mit Android Studio:** `android/` öffnen und die Variante `userRelease` oder `adminRelease` bauen.

### Signatur

Das Repo ist öffentlich, deshalb liegt **kein** Signatur-Key darin.

- **Ohne Secrets:** Jeder Build wird mit einem zufälligen Wegwerf-Key signiert. Niemand sonst hat diesen Key, gefälschte Updates sind also unmöglich. Dafür musst du die App vor jedem Update einmal deinstallieren.
- **Mit eigenem Key (empfohlen):** Updates installieren sich dann einfach über die alte Version. So legst du den Key an:

```bash
keytool -genkeypair -keystore release.jks -alias phoneipnumber -keyalg EC -groupname secp256r1 -validity 36500 -dname CN=PhoneIPNumber
base64 -w0 release.jks
```

Dann im Repo unter Settings → Secrets and variables → Actions zwei Secrets anlegen:

- `KEYSTORE_BASE64`: die Base64-Ausgabe
- `KEYSTORE_PASSWORD`: das Passwort, das du bei `keytool` gewählt hast

`release.jks` niemals committen, es steht in `.gitignore`.

## Fehlersuche

| Problem | Lösung |
|---|---|
| App: „Server nicht erreichbar“ | Tailscale auf dem Handy an? `tailscale ping <server>` testen |
| Server startet nicht: `no Tailscale address` | `tailscale up` im Container ausführen. Bei LXC `/dev/net/tun` prüfen |
| Anruf baut sich nicht auf | UDP `3478` und `49160–49200` auf der Tailscale-IP müssen frei sein. Log: `journalctl -u phoneipnumber -f` |
| Anrufe kommen bei geschlossener App nicht an | Akku-Optimierung für die App ausschalten. Unter Android 14+ im Profil „Vollbild-Benachrichtigungen“ erlauben |
| „Auf einem anderen Gerät angemeldet“ | Dieselbe Nummer ist woanders online, z. B. in der normalen und der Admin-App gleichzeitig. Mit „Hier verbinden“ übernehmen |

## Bekannte Grenzen

- `db.json` wird bei jeder Änderung komplett neu geschrieben. Das ist für einige hundert Konten ausgelegt.
- Die Brute-Force-Zähler liegen im Arbeitsspeicher und sind nach einem Neustart zurückgesetzt.
- Nur 1:1-Anrufe, keine Gruppen, kein Video, keine Mailbox.
- Klingeln bei geschlossener App braucht den dauerhaften Hintergrunddienst. Firebase-Push gibt es bewusst nicht.
- Die Sperre nach 5 Fehlversuchen gilt pro Benutzername. Wer im Tailnet ist, kann damit ein Konto 15 Minuten lang aussperren.
- Das Relay hat 41 Ports (`49160–49200`), also maximal etwa 40 gleichzeitige Anrufe. Ein böswilliger Nutzer könnte sie belegen.
