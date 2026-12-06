#!/usr/bin/env bash
# Installs the Metrolist Connect relay on Ubuntu 24.04 (e.g. an AWS EC2 instance) behind Caddy,
# which gets the TLS certificate. Needs ports 80 and 443 open to the internet.
#
#   sudo bash setup-ubuntu.sh connect-relay.zip <duckdns name> <duckdns token>
#   sudo bash setup-ubuntu.sh connect-relay.zip <your own domain>
#
# DuckDNS: sign in at duckdns.org, add a name, and copy the token shown there. The script points the
# name at this server's public IP, so give an EC2 instance an Elastic IP first.
# Own domain: point its A record at this server first.
set -euo pipefail

USAGE="usage: sudo bash setup-ubuntu.sh connect-relay.zip <duckdns name> <token>  |  <your domain>"
ZIP=${1:?$USAGE}
DOMAIN=${2:?$USAGE}
TOKEN=${3:-}

[[ $DOMAIN == *.* ]] || DOMAIN="$DOMAIN.duckdns.org"
if [[ $DOMAIN == *.duckdns.org ]]; then
    [ -n "$TOKEN" ] || { echo "$USAGE" >&2; exit 1; }
    # Without ip=, DuckDNS uses the address the request comes from: this server's public IP.
    [ "$(curl -s "https://www.duckdns.org/update?domains=${DOMAIN%.duckdns.org}&token=$TOKEN")" = OK ] ||
        { echo "DuckDNS rejected the name or token." >&2; exit 1; }
fi

apt-get update -q
apt-get install -y -q openjdk-21-jre-headless caddy unzip

rm -rf /opt/connect-relay
unzip -q "$ZIP" -d /opt

cat > /etc/systemd/system/connect-relay.service <<EOF
[Unit]
Description=Metrolist Connect relay
After=network-online.target

[Service]
ExecStart=/opt/connect-relay/bin/connect-relay
Environment=PORT=8080 TRUST_PROXY=true JAVA_OPTS=-Xmx128m
DynamicUser=yes
Restart=always

[Install]
WantedBy=multi-user.target
EOF

cat > /etc/caddy/Caddyfile <<EOF
$DOMAIN {
	reverse_proxy /connect localhost:8080
	reverse_proxy /health localhost:8080
}
EOF

systemctl daemon-reload
systemctl enable --now connect-relay
systemctl restart caddy

for _ in $(seq 30); do
    curl -sf "https://$DOMAIN/health" >/dev/null && break
    sleep 2
done
curl -sf "https://$DOMAIN/health" >/dev/null && echo "Relay is up." || echo "Health check failed: see journalctl -u caddy -u connect-relay"
echo "Relay address for Metrolist: wss://$DOMAIN/connect"
