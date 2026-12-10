# Nexus Backend container. Platform-neutral: runs on any host that runs containers (decision D5 picks which).
# Build the distribution first, from the project folder:
#   .\gradlew.bat :backend:installDist
#   docker build -t battle-nexus-backend backend
# Run (state lives in /data, so mount a persistent volume there):
#   docker run -p 8787:8787 -p 8788:8788 -v nexus-data:/data -e NEXUS_ADMIN_TOKEN=<long random secret> battle-nexus-backend
#
# Ports: 8787 = HTTP API (PORT overrides), 8788 = TCP relay (NEXUS_RELAY_PORT overrides; "--no-relay" disables).
# The relay is raw TCP, so the host must allow inbound TCP, which pure "serverless function" platforms do not.
FROM eclipse-temurin:21-jre
WORKDIR /app
COPY build/install/backend/ /app/
ENV NEXUS_DATA=/data
VOLUME /data
EXPOSE 8787 8788
ENTRYPOINT ["/app/bin/backend"]
