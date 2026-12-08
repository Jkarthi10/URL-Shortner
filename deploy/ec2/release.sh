#!/usr/bin/env bash
# Runs ON the server (called by deploy.sh): makes a release current and (re)starts the stack.
# Docker volumes (database, certificates) belong to the compose project, not the release, so they persist.
set -euo pipefail

RELEASE=${1:?usage: release.sh /opt/url-shortener/releases/<commit>}
BASE=/opt/url-shortener

ln -sfn "$RELEASE" "$BASE/current"
cd "$BASE/current"
COMPOSE=(docker compose --env-file "$BASE/.env" -f docker-compose.yml -f docker-compose.prod.yml)

echo "Building and starting $(basename "$RELEASE") (the first build downloads dependencies and takes a few minutes)..."
"${COMPOSE[@]}" up -d --build --remove-orphans

for attempt in $(seq 1 60); do
  # The app's port isn't published; ask from inside the network, through the Caddy container.
  if "${COMPOSE[@]}" exec -T caddy wget -qO- http://app:8080/actuator/health/readiness 2>/dev/null | grep -q '"UP"'; then
    echo "App is UP on release $(basename "$RELEASE")."
    ls -1dt "$BASE"/releases/* | tail -n +4 | xargs -r rm -rf   # keep the 3 newest releases
    docker image prune -f >/dev/null
    exit 0
  fi
  sleep 5
done

echo "The app did not become ready within 5 minutes. Last log lines:"
"${COMPOSE[@]}" logs --tail 80 app
exit 1
