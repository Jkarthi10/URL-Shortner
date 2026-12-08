#!/usr/bin/env bash
# Ships the current commit to the server and restarts the stack there. Run from your machine:
#
#   deploy/ec2/deploy.sh
#
# The code goes over SSH as a `git archive` of HEAD, so the server needs no GitHub access (works with a
# private repo too). Uncommitted changes are not deployed. The server keeps the last 3 releases.
set -euo pipefail
export MSYS_NO_PATHCONV=1

REGION=${AWS_REGION:-ap-south-1}
NAME=url-shortener
KEY_FILE=${KEY_FILE:-$HOME/.ssh/$NAME-$REGION.pem}
cd "$(git rev-parse --show-toplevel)"

IP=${SERVER_IP:-$(aws --region "$REGION" --output text ec2 describe-addresses \
  --filters "Name=tag:Name,Values=$NAME" --query 'Addresses[0].PublicIp' | tr -d '\r')}
[ -n "$IP" ] && [ "$IP" != None ] || { echo "No server found. Run deploy/ec2/provision.sh first."; exit 1; }

SHA=$(git rev-parse --short HEAD)
[ -z "$(git status --porcelain)" ] || echo "Note: you have uncommitted changes. Only commit $SHA is deployed."
SSH=(ssh -i "$KEY_FILE" -o StrictHostKeyChecking=accept-new -o ConnectTimeout=10 "ubuntu@$IP")

echo "Waiting for the server to finish its first-boot setup (a few minutes on a new server)..."
for attempt in $(seq 1 60); do
  if "${SSH[@]}" test -f /var/lib/url-shortener-bootstrap-done 2>/dev/null; then break; fi
  [ "$attempt" -lt 60 ] || { echo "Setup didn't finish. On the server: sudo tail -50 /var/log/cloud-init-output.log"; exit 1; }
  sleep 10
done

WORK=$(mktemp -d)
# core.autocrlf=false: ship the repository's LF line endings, even from Windows (shell scripts need them).
git -c core.autocrlf=false archive --format=tar.gz -o "$WORK/release.tar.gz" HEAD
echo "Uploading commit $SHA to $IP..."
scp -q -i "$KEY_FILE" -o StrictHostKeyChecking=accept-new "$WORK/release.tar.gz" "ubuntu@$IP:/tmp/release-$SHA.tar.gz"
rm -rf "$WORK"

"${SSH[@]}" "set -e
  dir=/opt/url-shortener/releases/$SHA
  rm -rf \"\$dir\" && mkdir -p \"\$dir\"
  tar -xzf /tmp/release-$SHA.tar.gz -C \"\$dir\" && rm /tmp/release-$SHA.tar.gz
  bash \"\$dir/deploy/ec2/release.sh\" \"\$dir\""
