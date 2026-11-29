# PhoneIPNumber

Selbst gehostete, Ende-zu-Ende-verschlüsselte Telefonie über Tailscale. Nummern haben das Format `192.168.x.x`.

- **Server:** `server/` (Go). Installation: `deploy/install.sh`
- **Apps:** `android/`, zwei APKs: `PhoneIPNumber` und `PhoneIPNumber Admin`
- **Downloads:** [Releases](../../releases/latest). Jeder Push baut Server und APKs neu.
- **Alle Details:** [DEVELOPER.md](DEVELOPER.md)
- **Infoseite:** `docs/index.html` (GitHub Pages: Settings → Pages → Branch, Ordner `/docs`)

## Schnellstart

1. Debian-Container: Tailscale installieren und `tailscale up` ausführen.
2. Aus dem neuesten Release `phoneipnumber-server-linux-amd64`, `install.sh`, `update.sh` und `phoneipnumber.service` laden und `sh install.sh` ausführen.
3. Admin-App installieren, Tailscale-IP des Servers und den angezeigten Einrichtungscode eingeben.
4. Im Tab „Konten“ Leute anlegen. Sie nutzen die normale App.
5. Updates: `phoneipnumber-update` auf dem Server. Die Apps melden neue Versionen selbst.

Web-Dashboard: `http://<tailscale-ip>:8080` oder `https://<lan-ip>:8443`. Ohne Tailscale geht es auch im Heimnetz oder über eine öffentliche IP, siehe [DEVELOPER.md](DEVELOPER.md).
