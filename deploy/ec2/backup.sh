#!/usr/bin/env bash
# Runs ON the server from cron (installed by bootstrap.sh): nightly PostgreSQL dump, 7 days kept.
#
# Restore:  docker exec -i url-shortener-postgres-1 pg_restore -U shortener -d urlshortener --clean < FILE.dump
set -euo pipefail

DIR=/var/backups/url-shortener
mkdir -p "$DIR"
FILE="$DIR/urlshortener-$(date -u +%Y-%m-%d).dump"

docker exec url-shortener-postgres-1 pg_dump -U shortener -d urlshortener --format=custom > "$FILE.partial"
mv "$FILE.partial" "$FILE"
find "$DIR" -name '*.dump' -mtime +7 -delete
echo "$(date -u +%FT%TZ) backup ok: $FILE ($(du -h "$FILE" | cut -f1))"
