#!/bin/bash
# First-boot setup for the URL shortener server. Passed to EC2 as user-data by provision.sh and run
# once, as root, by cloud-init. __DOMAIN__ and __ADMIN_EMAILS__ are filled in by provision.sh.
#
# Logs: /var/log/cloud-init-output.log on the server.
set -euxo pipefail

DOMAIN="__DOMAIN__"
ADMIN_EMAILS="__ADMIN_EMAILS__"
BASE=/opt/url-shortener

# 2 GB of swap: the Maven build and the JVM share a 2 GB instance with PostgreSQL and Redis.
if [ ! -f /swapfile ]; then
  fallocate -l 2G /swapfile
  chmod 600 /swapfile
  mkswap /swapfile
  swapon /swapfile
  echo '/swapfile none swap sw 0 0' >> /etc/fstab
fi

# Docker Engine + Compose plugin. Container logs are rotated so they can never fill the disk.
mkdir -p /etc/docker
cat > /etc/docker/daemon.json <<'JSON'
{ "log-driver": "json-file", "log-opts": { "max-size": "10m", "max-file": "5" } }
JSON
curl -fsSL https://get.docker.com | sh
usermod -aG docker ubuntu
systemctl enable --now docker

# Secrets are generated here, on the server. They never pass through user-data, the AWS API or a laptop.
mkdir -p "$BASE/releases"
if [ ! -f "$BASE/.env" ]; then
  umask 077
  cat > "$BASE/.env" <<ENV
SITE_ADDRESS=$DOMAIN
APP_BASE_URL=https://$DOMAIN
POSTGRES_PASSWORD=$(openssl rand -hex 24)
APP_SHORT_CODE_SECRET=$(openssl rand -hex 32)
ADMIN_EMAILS=$ADMIN_EMAILS
GOOGLE_SAFE_BROWSING_API_KEY=
ENV
fi
chown -R ubuntu:ubuntu "$BASE"

# Nightly database backup at 03:15 UTC, kept for 7 days (see backup.sh).
mkdir -p /var/backups/url-shortener
cat > /etc/cron.d/url-shortener-backup <<'CRON'
15 3 * * * root /opt/url-shortener/current/deploy/ec2/backup.sh >> /var/log/url-shortener-backup.log 2>&1
CRON

touch /var/lib/url-shortener-bootstrap-done
