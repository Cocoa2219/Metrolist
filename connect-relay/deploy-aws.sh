#!/usr/bin/env bash
# Deploys the relay to a new EC2 instance without SSH: the build goes through a temporary private S3
# bucket, and the instance installs itself at boot with setup-ubuntu.sh. Run from any directory:
#
#   bash connect-relay/deploy-aws.sh <duckdns name>
#
# Reads METRO_AWS_ACCESS_KEY_ID, METRO_AWS_SECRET_ACCESS_KEY, METRO_AWS_REGION and METRO_DUCKDNS_TOKEN.
# The IAM user needs AmazonEC2FullAccess and AmazonS3FullAccess. METRO_INSTANCE_TYPE defaults to t4g.micro.
# Optional SSH access: METRO_KEY_NAME names an existing EC2 key pair, METRO_SSH_CIDR (e.g. 1.2.3.4/32) opens port 22.
# Everything it creates is named or tagged metrolist-relay; the Elastic IP is reused on later runs.
set -euo pipefail

NAME=${1:?usage: bash connect-relay/deploy-aws.sh <duckdns name>}
NAME=${NAME%.duckdns.org}
DOMAIN=$NAME.duckdns.org
TOKEN=${METRO_DUCKDNS_TOKEN:?set METRO_DUCKDNS_TOKEN}
export AWS_ACCESS_KEY_ID=${METRO_AWS_ACCESS_KEY_ID:?set METRO_AWS_ACCESS_KEY_ID}
export AWS_SECRET_ACCESS_KEY=${METRO_AWS_SECRET_ACCESS_KEY:?set METRO_AWS_SECRET_ACCESS_KEY}
export AWS_DEFAULT_REGION=${METRO_AWS_REGION:?set METRO_AWS_REGION}
export AWS_PAGER=""
TYPE=${METRO_INSTANCE_TYPE:-t4g.micro}
KEY=${METRO_KEY_NAME:-}
SSH_CIDR=${METRO_SSH_CIDR:-}
[[ $TYPE == *g.* ]] && ARCH=arm64 || ARCH=amd64
TAG=metrolist-relay
q() { aws "$@" --output text; }

cd "$(dirname "$0")/.."
RUNNING=$(q ec2 describe-instances --filters Name=tag:Name,Values=$TAG Name=instance-state-name,Values=pending,running,stopping,stopped --query 'Reservations[].Instances[].InstanceId')
[ -z "$RUNNING" ] || { echo "A $TAG instance already exists ($RUNNING). Terminate it first to redeploy." >&2; exit 1; }

echo "Building the relay..."
./gradlew -q :connect-relay:distZip

echo "Uploading to a temporary S3 bucket..."
BUCKET=$TAG-$(q sts get-caller-identity --query Account)-$AWS_DEFAULT_REGION
aws s3api head-bucket --bucket "$BUCKET" 2>/dev/null || aws s3 mb "s3://$BUCKET" >/dev/null
trap 'aws s3 rb "s3://$BUCKET" --force >/dev/null 2>&1 || true' EXIT
aws s3 cp --quiet connect-relay/build/distributions/connect-relay.zip "s3://$BUCKET/"
aws s3 cp --quiet connect-relay/setup-ubuntu.sh "s3://$BUCKET/"
ZIP_URL=$(aws s3 presign "s3://$BUCKET/connect-relay.zip" --expires-in 3600)
SETUP_URL=$(aws s3 presign "s3://$BUCKET/setup-ubuntu.sh" --expires-in 3600)

echo "Preparing the network..."
VPC=$(q ec2 describe-vpcs --filters Name=is-default,Values=true --query 'Vpcs[0].VpcId')
SG=$(q ec2 describe-security-groups --filters Name=group-name,Values=$TAG Name=vpc-id,Values="$VPC" --query 'SecurityGroups[0].GroupId')
if [ "$SG" = None ]; then
    SG=$(q ec2 create-security-group --group-name $TAG --description "Metrolist Connect relay" --vpc-id "$VPC" --query GroupId)
    for port in 80 443; do
        aws ec2 authorize-security-group-ingress --group-id "$SG" --protocol tcp --port $port --cidr 0.0.0.0/0 >/dev/null
    done
fi
[ -z "$SSH_CIDR" ] || aws ec2 authorize-security-group-ingress --group-id "$SG" --protocol tcp --port 22 --cidr "$SSH_CIDR" >/dev/null 2>&1 || true
ALLOC=$(q ec2 describe-addresses --filters Name=tag:Name,Values=$TAG --query 'Addresses[0].AllocationId')
[ "$ALLOC" != None ] || ALLOC=$(q ec2 allocate-address --domain vpc \
    --tag-specifications "ResourceType=elastic-ip,Tags=[{Key=Name,Value=$TAG}]" --query AllocationId)
EIP=$(q ec2 describe-addresses --allocation-ids "$ALLOC" --query 'Addresses[0].PublicIp')

AMI=$(q ec2 describe-images --owners 099720109477 \
    --filters "Name=name,Values=ubuntu/images/hvm-ssd-gp3/ubuntu-noble-24.04-$ARCH-server-*" \
    --query 'sort_by(Images,&CreationDate)[-1].ImageId')

# setup-ubuntu.sh points DuckDNS at the address it sees, so wait until the Elastic IP is attached.
USER_DATA=$(cat <<EOF
#!/bin/bash
exec > /var/log/relay-setup.log 2>&1
imds() { curl -sf -H "X-aws-ec2-metadata-token: \$(curl -sf -X PUT http://169.254.169.254/latest/api/token -H 'X-aws-ec2-metadata-token-ttl-seconds: 60')" "http://169.254.169.254/latest/meta-data/\$1"; }
until [ "\$(imds public-ipv4)" = "$EIP" ]; do sleep 5; done
cd /root
curl -sfo connect-relay.zip '$ZIP_URL'
curl -sfo setup-ubuntu.sh '$SETUP_URL'
bash setup-ubuntu.sh connect-relay.zip '$NAME' '$TOKEN'
EOF
)

echo "Launching $TYPE ($AMI) at $EIP..."
INSTANCE=$(q ec2 run-instances --image-id "$AMI" --instance-type "$TYPE" --security-group-ids "$SG" ${KEY:+--key-name "$KEY"} \
    --user-data "$USER_DATA" --metadata-options HttpTokens=required \
    --tag-specifications "ResourceType=instance,Tags=[{Key=Name,Value=$TAG}]" --query 'Instances[0].InstanceId')
aws ec2 wait instance-running --instance-ids "$INSTANCE"
aws ec2 associate-address --allocation-id "$ALLOC" --instance-id "$INSTANCE" >/dev/null

echo "Waiting for https://$DOMAIN/health (installing takes a few minutes)..."
for _ in $(seq 90); do
    if [ "$(curl -sf "https://$DOMAIN/health")" = ok ]; then
        echo "Relay is up. Relay address for Metrolist: wss://$DOMAIN/connect"
        exit 0
    fi
    sleep 10
done
echo "Not up after 15 minutes. Boot log: aws ec2 get-console-output --instance-id $INSTANCE --latest" >&2
exit 1
