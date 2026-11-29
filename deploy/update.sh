#!/bin/sh
# Updates PhoneIPNumber to the latest GitHub release.
# All data (accounts, numbers, keys, TLS certificate) in /var/lib/phoneipnumber stays untouched.
# Usage (as root):  phoneipnumber-update        (or: sh update.sh)
#                   phoneipnumber-update --force   reinstall even if already current
set -eu
REPO="NoGGCraftNIght-commits/PhoneIPNumber"
URL="https://github.com/$REPO/releases/latest/download"
BIN="phoneipnumber-server-linux-$(dpkg --print-architecture)"
DATA=/var/lib/phoneipnumber
[ "$(id -u)" = 0 ] || { echo "Please run as root"; exit 1; }

TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT
cd "$TMP"
echo "Downloading latest release..."
for f in "$BIN" phoneipnumber.service update.sh SHA256SUMS; do
  curl -fsSL -o "$f" "$URL/$f"
done
# Refuse broken or truncated downloads.
grep -E "  ($BIN|phoneipnumber.service|update.sh)\$" SHA256SUMS | sha256sum -c --quiet -
chmod 755 "$BIN"

NEW=$(./"$BIN" -version)
OLD=$(/usr/local/bin/phoneipnumber -version 2>/dev/null || echo "old")
if [ "$NEW" = "$OLD" ] && [ "${1:-}" != "--force" ]; then
  echo "Already up to date ($OLD)."
  exit 0
fi

# Safety copies: database and previous binary.
[ -f "$DATA/db.json" ] && cp -p "$DATA/db.json" "$DATA/db.json.bak-$OLD"
cp -p /usr/local/bin/phoneipnumber /usr/local/bin/phoneipnumber.old

install -m 755 "$BIN" /usr/local/bin/phoneipnumber
install -m 644 phoneipnumber.service /etc/systemd/system/phoneipnumber.service
install -m 755 update.sh /usr/local/bin/phoneipnumber-update
systemctl daemon-reload
systemctl restart phoneipnumber
sleep 3

if systemctl is-active --quiet phoneipnumber; then
  echo "Updated $OLD -> $NEW. All data kept (backup: $DATA/db.json.bak-$OLD)."
else
  echo "New version did not start. Rolling back to $OLD."
  install -m 755 /usr/local/bin/phoneipnumber.old /usr/local/bin/phoneipnumber
  systemctl restart phoneipnumber
  journalctl -u phoneipnumber -n 20 --no-pager
  exit 1
fi
