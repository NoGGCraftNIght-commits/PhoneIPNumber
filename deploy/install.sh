#!/bin/sh
# Installs PhoneIPNumber as a systemd service on Debian.
# Usage (as root, in the folder with the downloaded files):  sh install.sh
set -e
ARCH=$(dpkg --print-architecture)   # amd64 | arm64
BIN="phoneipnumber-server-linux-$ARCH"
[ -f "$BIN" ] || { echo "Missing $BIN in this folder"; exit 1; }
command -v tailscale >/dev/null || { echo "Install Tailscale first: curl -fsSL https://tailscale.com/install.sh | sh && tailscale up"; exit 1; }

install -m 755 "$BIN" /usr/local/bin/phoneipnumber
id phoneipnumber >/dev/null 2>&1 || useradd --system --home-dir /var/lib/phoneipnumber --shell /usr/sbin/nologin phoneipnumber
install -d -m 700 -o phoneipnumber -g phoneipnumber /var/lib/phoneipnumber
install -m 644 phoneipnumber.service /etc/systemd/system/phoneipnumber.service
systemctl daemon-reload
systemctl enable phoneipnumber
systemctl restart phoneipnumber
sleep 2
echo
journalctl -u phoneipnumber -n 5 --no-pager -o cat | grep -E "Setup code|listening|no Tailscale" | tail -2 || true
echo
echo "Done. If a setup code is shown above, enter it in the Admin app."
