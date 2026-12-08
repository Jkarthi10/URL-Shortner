#!/usr/bin/env bash
# Creates (or reuses) everything the single-server deployment needs, then prints the server's address.
# Safe to re-run: existing resources are found by name and reused; re-running also refreshes the SSH
# rule to your current IP.
#
#   DOMAIN=myshortener.duckdns.org ADMIN_EMAILS=you@example.com deploy/ec2/provision.sh
#
# Creates: an ed25519 key pair (private key saved to ~/.ssh), a security group (HTTP/HTTPS from anywhere,
# SSH from your IP only), a t3.small Ubuntu 24.04 instance with an encrypted 20 GB disk, and an Elastic IP.
# Needs the AWS CLI signed in with permission to manage EC2 (e.g. the AmazonEC2FullAccess policy).
set -euo pipefail
export MSYS_NO_PATHCONV=1   # Git Bash on Windows: don't rewrite "/dev/sda1" and friends into Windows paths

REGION=${AWS_REGION:-ap-south-1}
NAME=url-shortener
INSTANCE_TYPE=${INSTANCE_TYPE:-t3.small}
KEY_FILE=${KEY_FILE:-$HOME/.ssh/$NAME-$REGION.pem}
DOMAIN=${DOMAIN:?Set DOMAIN, e.g. DOMAIN=myshortener.duckdns.org}
ADMIN_EMAILS=${ADMIN_EMAILS:-}
SCRIPT_DIR=$(cd "$(dirname "$0")" && pwd)

aws_() { aws --region "$REGION" --output text "$@" | tr -d '\r'; }

echo "AWS account $(aws_ sts get-caller-identity --query Account), region $REGION"

# --- 1. Key pair: the private key is written to your machine only -------------------------------
if aws_ ec2 describe-key-pairs --key-names "$NAME" >/dev/null 2>&1; then
  [ -f "$KEY_FILE" ] || { echo "Key pair '$NAME' exists in AWS but $KEY_FILE is missing."; exit 1; }
  echo "Key pair:       $NAME (existing)"
else
  mkdir -p "$(dirname "$KEY_FILE")"
  aws_ ec2 create-key-pair --key-name "$NAME" --key-type ed25519 \
    --tag-specifications "ResourceType=key-pair,Tags=[{Key=Project,Value=$NAME}]" \
    --query KeyMaterial > "$KEY_FILE"
  chmod 600 "$KEY_FILE"
  echo "Key pair:       $NAME (private key saved to $KEY_FILE)"
fi

# --- 2. Security group in the default VPC ----------------------------------------------------------
VPC=$(aws_ ec2 describe-vpcs --filters Name=isDefault,Values=true --query 'Vpcs[0].VpcId')
[ "$VPC" != None ] || { echo "No default VPC in $REGION."; exit 1; }
SG=$(aws_ ec2 describe-security-groups --filters "Name=group-name,Values=$NAME" "Name=vpc-id,Values=$VPC" \
  --query 'SecurityGroups[0].GroupId')
if [ "$SG" = None ]; then
  SG=$(aws_ ec2 create-security-group --group-name "$NAME" --vpc-id "$VPC" \
    --description "URL shortener: web from anywhere, SSH from the admin IP" \
    --tag-specifications "ResourceType=security-group,Tags=[{Key=Name,Value=$NAME},{Key=Project,Value=$NAME}]" \
    --query GroupId)
  aws_ ec2 authorize-security-group-ingress --group-id "$SG" --ip-permissions \
    'IpProtocol=tcp,FromPort=80,ToPort=80,IpRanges=[{CidrIp=0.0.0.0/0}],Ipv6Ranges=[{CidrIpv6=::/0}]' \
    'IpProtocol=tcp,FromPort=443,ToPort=443,IpRanges=[{CidrIp=0.0.0.0/0}],Ipv6Ranges=[{CidrIpv6=::/0}]' \
    'IpProtocol=udp,FromPort=443,ToPort=443,IpRanges=[{CidrIp=0.0.0.0/0}],Ipv6Ranges=[{CidrIpv6=::/0}]' >/dev/null
fi
MY_IP=$(curl -fsS https://checkip.amazonaws.com | tr -d '\r\n')
aws_ ec2 authorize-security-group-ingress --group-id "$SG" --protocol tcp --port 22 --cidr "$MY_IP/32" \
  >/dev/null 2>&1 || true   # already allowed
echo "Security group: $SG (80/443 open, SSH from $MY_IP only)"

# --- 3. Instance -------------------------------------------------------------------------------------
INSTANCE=$(aws_ ec2 describe-instances \
  --filters "Name=tag:Name,Values=$NAME" Name=instance-state-name,Values=pending,running,stopping,stopped \
  --query 'Reservations[0].Instances[0].InstanceId')
if [ "$INSTANCE" = None ]; then
  AMI=$(aws_ ec2 describe-images --owners 099720109477 \
    --filters 'Name=name,Values=ubuntu/images/hvm-ssd-gp3/ubuntu-noble-24.04-amd64-server-*' Name=state,Values=available \
    --query 'sort_by(Images,&CreationDate)[-1].ImageId')
  WORK=$(mktemp -d)
  sed -e "s|__DOMAIN__|$DOMAIN|" -e "s|__ADMIN_EMAILS__|$ADMIN_EMAILS|" "$SCRIPT_DIR/bootstrap.sh" | tr -d '\r' > "$WORK/user-data.sh"
  USER_DATA="$WORK/user-data.sh"
  command -v cygpath >/dev/null && USER_DATA=$(cygpath -m "$USER_DATA")
  INSTANCE=$(aws_ ec2 run-instances --image-id "$AMI" --instance-type "$INSTANCE_TYPE" \
    --key-name "$NAME" --security-group-ids "$SG" \
    --block-device-mappings '[{"DeviceName":"/dev/sda1","Ebs":{"VolumeSize":20,"VolumeType":"gp3","Encrypted":true,"DeleteOnTermination":true}}]' \
    --metadata-options HttpTokens=required,HttpEndpoint=enabled \
    --credit-specification CpuCredits=standard \
    --user-data "file://$USER_DATA" \
    --tag-specifications "ResourceType=instance,Tags=[{Key=Name,Value=$NAME},{Key=Project,Value=$NAME}]" \
                         "ResourceType=volume,Tags=[{Key=Name,Value=$NAME},{Key=Project,Value=$NAME}]" \
    --query 'Instances[0].InstanceId')
  rm -rf "$WORK"
  echo "Instance:       $INSTANCE (new $INSTANCE_TYPE, Ubuntu 24.04 $AMI), waiting for it to start..."
else
  echo "Instance:       $INSTANCE (existing)"
fi
aws_ ec2 wait instance-running --instance-ids "$INSTANCE"

# --- 4. Elastic IP: a fixed address that survives stop/start -------------------------------------------
ALLOC=$(aws_ ec2 describe-addresses --filters "Name=tag:Name,Values=$NAME" --query 'Addresses[0].AllocationId')
if [ "$ALLOC" = None ]; then
  ALLOC=$(aws_ ec2 allocate-address --domain vpc \
    --tag-specifications "ResourceType=elastic-ip,Tags=[{Key=Name,Value=$NAME},{Key=Project,Value=$NAME}]" \
    --query AllocationId)
fi
aws_ ec2 associate-address --allocation-id "$ALLOC" --instance-id "$INSTANCE" >/dev/null
IP=$(aws_ ec2 describe-addresses --allocation-ids "$ALLOC" --query 'Addresses[0].PublicIp')

cat <<SUMMARY

Server ready: $IP

  1. Point $DOMAIN at $IP (on duckdns.org: paste the IP next to the domain, click "update ip").
  2. Deploy:   deploy/ec2/deploy.sh
  3. SSH:      ssh -i $KEY_FILE ubuntu@$IP
SUMMARY
