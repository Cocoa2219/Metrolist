# Metrolist Connect relay.
#
# Build (from the repository root):
#   ./gradlew :connect-relay:installDist
#   docker build -t metrolist-relay connect-relay
# Run behind a TLS proxy such as Caddy (see Caddyfile):
#   docker run -d --restart unless-stopped -p 127.0.0.1:8080:8080 -e TRUST_PROXY=true metrolist-relay
# Then set "wss://<your domain>/connect" as the relay address in Metrolist > Settings > Integrations > Metrolist Connect.
FROM eclipse-temurin:21-jre
COPY build/install/connect-relay /app
ENV PORT=8080
EXPOSE 8080
USER 65534
CMD ["/app/bin/connect-relay"]
