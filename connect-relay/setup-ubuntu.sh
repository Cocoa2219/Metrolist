#!/usr/bin/env bash
# Installs the Metrolist Connect relay on Ubuntu 24.04 (e.g. an AWS EC2 instance) behind Caddy,
# which gets the TLS certificate. Needs ports 80 and 443 open to the internet.
#
#   sudo bash setup-ubuntu.sh connect-relay.zip [domain]
#
# Without a domain on EC2 it uses <public-ip>.sslip.io, so give the instance an Elastic IP first.
set -euo pipefail

ZIP=${1:?usage: sudo bash setup-ubuntu.sh connect-relay.zip [domain]}
DOMAIN=${2:-}

if [ -z "$DOMAIN" ]; then
    TOKEN=$(curl -sf -X PUT http://169.254.169.254/latest/api/token -H "X-aws-ec2-metadata-token-ttl-seconds: 60")
    IP=$(curl -sf -H "X-aws-ec2-metadata-token: $TOKEN" http://169.254.169.254/latest/meta-data/public-ipv4)
    DOMAIN="${IP//./-}.sslip.io"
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
