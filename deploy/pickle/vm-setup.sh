#!/usr/bin/env bash
# pickle VM 을 처음 한 번 준비한다. sudo 로 실행한다: sudo bash vm-setup.sh <env 파일> <로그인 사용자>
# env 파일은 deploy/pickle/pickle.env.example 을 채운 것이다. /etc/ktc4/pickle.env 로 옮기고 원본은 지운다.
# 로그인 사용자를 docker 그룹에 넣어, 이후 점검과 법령 받기를 sudo 없이 SSH 로 할 수 있게 한다.
set -euo pipefail

env_src=$1
login_user=$2
repo_url=https://github.com/yuyeol3/ktc4-pusan-4-next.git
image_prefix=ghcr.io/yuyeol3/ktc4-pusan-4-next

apt-get update -q
apt-get install -y -q docker.io docker-compose-v2 git
systemctl enable --now docker
usermod -aG docker "$login_user"

# 메모리가 2 GiB 라 swap 을 둔다
if ! swapon --show | grep -q /swapfile; then
    fallocate -l 2G /swapfile && chmod 600 /swapfile && mkswap /swapfile && swapon /swapfile
    grep -q '^/swapfile ' /etc/fstab || echo '/swapfile none swap sw 0 0' >> /etc/fstab
fi

mkdir -p /opt/ktc4 /etc/ktc4
[[ -d /opt/ktc4/repo/.git ]] || git clone -q "$repo_url" /opt/ktc4/repo

# docker 그룹은 이미 root 와 같은 권한이라, env 를 그 그룹에 읽게 해도 노출이 넓어지지 않는다
sed -e "s|^IMAGE_PREFIX=.*|IMAGE_PREFIX=$image_prefix|" \
    -e "s|^WEB_PORT=.*|WEB_PORT=8080|" \
    -e "s|^APP_AUTH_COOKIE_SECURE=.*|APP_AUTH_COOKIE_SECURE=true|" "$env_src" > /etc/ktc4/pickle.env
chown root:docker /etc/ktc4/pickle.env
chmod 640 /etc/ktc4/pickle.env
rm -f "$env_src"

cp /opt/ktc4/repo/deploy/pickle/ktc4-pickle-poll.service /opt/ktc4/repo/deploy/pickle/ktc4-pickle-poll.timer /etc/systemd/system/
systemctl daemon-reload
systemctl enable --now ktc4-pickle-poll.timer
echo "준비 끝. 배포 로그: journalctl -u ktc4-pickle-poll.service -f"
