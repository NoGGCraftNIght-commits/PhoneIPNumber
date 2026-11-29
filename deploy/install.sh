#!/bin/sh
# Installs PhoneIPNumber as a systemd service on Debian.
# Usage (as root, in the folder with the downloaded files):  sh install.sh
set -e
ARCH=$(dpkg --print-architecture)   # amd64 | arm64
BIN="phoneipnumber-server-linux-$ARCH"
[ -f "$BIN" ] || { echo "Missing $BIN in this folder"; exit 1; }
command -v tailscale >/dev/null || echo "Note: Tailscale not installed. Server runs HTTPS-only on the LAN (port 8443)."

install -m 755 "$BIN" /usr/local/bin/phoneipnumber
id phoneipnumber >/dev/null 2>&1 || useradd --system --home-dir /var/lib/phoneipnumber --shell /usr/sbin/nologin phoneipnumber
install -d -m 700 -o phoneipnumber -g phoneipnumber /var/lib/phoneipnumber
install -m 644 phoneipnumber.service /etc/systemd/system/phoneipnumber.service
[ -f update.sh ] && install -m 755 update.sh /usr/local/bin/phoneipnumber-update
systemctl daemon-reload
systemctl enable phoneipnumber
systemctl restart phoneipnumber
sleep 2
echo
journalctl -u phoneipnumber -n 8 --no-pager -o cat | grep -E "Setup code|Fingerprint|HTTP|no Tailscale" || true
echo
echo "Done. If a setup code is shown above, enter it in the Admin app or the web dashboard."
echo "Update later with:  phoneipnumber-update"
