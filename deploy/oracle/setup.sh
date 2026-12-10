#!/usr/bin/env bash
# Battle Nexus backend: one-shot setup for an Oracle Cloud (or any Ubuntu 22.04/24.04) server.
#
#   sudo bash setup.sh            first install, or re-run to update to a newer backend zip
#
# Put backend-0.0.1.zip next to this script first. What it does:
#   - installs Java 21 and Caddy (HTTPS with a free Let's Encrypt certificate)
#   - installs the backend as a systemd service that starts on boot and restarts if it crashes
#   - serves it at https://<your-ip-with-dashes>.sslip.io (no domain to buy)
#   - opens ports 80, 443 (website/API) and 8788 (battle relay) in the server's own firewall
# It prints the URL to put in the mod at the end.
set -euo pipefail

if [[ $EUID -ne 0 ]]; then echo "Run it with sudo: sudo bash setup.sh"; exit 1; fi
HERE="$(cd "$(dirname "$0")" && pwd)"
ZIP="$(ls "$HERE"/backend-*.zip 2>/dev/null | sort -V | tail -n 1 || true)"
if [[ -z "$ZIP" ]]; then echo "backend-*.zip not found next to setup.sh. Upload it first."; exit 1; fi

echo "== Finding this server's public IP"
IP="$(curl -fsS --max-time 10 https://api.ipify.org || curl -fsS --max-time 10 https://ifconfig.me || true)"
if [[ ! "$IP" =~ ^[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+$ ]]; then echo "Could not find the public IP (got '$IP')."; exit 1; fi
HOST="${NEXUS_HOST:-${IP//./-}.sslip.io}"
echo "   $IP  ->  https://$HOST"

echo "== Installing Java 21, unzip and Caddy"
export DEBIAN_FRONTEND=noninteractive
apt-get update -y
apt-get install -y openjdk-21-jre-headless unzip curl debian-keyring debian-archive-keyring apt-transport-https gnupg
if ! command -v caddy >/dev/null; then
  curl -1sLf 'https://dl.cloudsmith.io/public/caddy/stable/gpg.key' | gpg --dearmor --yes -o /usr/share/keyrings/caddy-stable-archive-keyring.gpg
  curl -1sLf 'https://dl.cloudsmith.io/public/caddy/stable/debian.deb.txt' > /etc/apt/sources.list.d/caddy-stable.list
  apt-get update -y
  apt-get install -y caddy
fi

echo "== Installing the backend from $(basename "$ZIP")"
id nexus >/dev/null 2>&1 || useradd --system --home /var/lib/nexus --shell /usr/sbin/nologin nexus
mkdir -p /opt/nexus /var/lib/nexus /etc/nexus
systemctl stop nexus-backend 2>/dev/null || true
rm -rf /opt/nexus/backend
TMP="$(mktemp -d)"
unzip -q "$ZIP" -d "$TMP"
mv "$TMP"/backend-* /opt/nexus/backend
rm -rf "$TMP"
chown -R nexus:nexus /var/lib/nexus

# The admin token is made once and kept across updates.
if [[ ! -f /etc/nexus/env ]]; then
  TOKEN="$(head -c 24 /dev/urandom | base64 | tr -dc 'A-Za-z0-9' | head -c 32)"
  cat > /etc/nexus/env <<EOF
PORT=8787
NEXUS_RELAY_PORT=8788
NEXUS_DATA=/var/lib/nexus
NEXUS_ADMIN_TOKEN=$TOKEN
JAVA_OPTS=-Xmx384m
EOF
  chmod 600 /etc/nexus/env
fi

cat > /etc/systemd/system/nexus-backend.service <<'EOF'
[Unit]
Description=Battle Nexus backend (API on 127.0.0.1:8787 behind Caddy, relay on 8788)
After=network-online.target
Wants=network-online.target

[Service]
User=nexus
EnvironmentFile=/etc/nexus/env
ExecStart=/opt/nexus/backend/bin/backend
Restart=always
RestartSec=5

[Install]
WantedBy=multi-user.target
EOF

echo "== HTTPS for $HOST"
cat > /etc/caddy/Caddyfile <<EOF
$HOST {
    reverse_proxy 127.0.0.1:8787
}
EOF

echo "== Opening ports 80, 443 and 8788 in the server firewall"
# Oracle's Ubuntu images ship iptables rules that reject everything but SSH.
for PORT in 80 443 8788; do
  iptables -C INPUT -p tcp --dport $PORT -j ACCEPT 2>/dev/null || iptables -I INPUT 5 -p tcp --dport $PORT -j ACCEPT
done
if command -v netfilter-persistent >/dev/null; then netfilter-persistent save; fi
if command -v ufw >/dev/null && ufw status | grep -q active; then ufw allow 80/tcp; ufw allow 443/tcp; ufw allow 8788/tcp; fi

systemctl daemon-reload
systemctl enable --now nexus-backend
systemctl restart caddy

echo "== Checking it answers (the HTTPS certificate can take up to a minute the first time)"
OK=""
for i in $(seq 1 30); do
  if curl -fsS --max-time 5 "https://$HOST/v1/tournaments" >/dev/null 2>&1; then OK=yes; break; fi
  sleep 3
done

echo
if [[ -n "$OK" ]]; then
  echo "Battle Nexus backend is up."
else
  echo "The backend is installed but https://$HOST did not answer yet."
  echo "Most likely the Oracle security list doesn't allow ports 80, 443 and 8788 (see the guide, step 3)."
  echo "Logs: sudo journalctl -u nexus-backend -n 50   and   sudo journalctl -u caddy -n 50"
fi
echo
echo "  Backend URL for the mod:  https://$HOST"
echo "  Admin token:              $(grep NEXUS_ADMIN_TOKEN /etc/nexus/env | cut -d= -f2)   (keep it private)"
echo
