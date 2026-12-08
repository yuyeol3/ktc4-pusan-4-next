#!/usr/bin/env bash
# VM 의 타이머(ktc4-pickle-poll.timer)가 몇 분마다 부른다. develop 에 새 커밋이 있고 그 커밋의 이미지가
# GHCR 에 다 올라왔으면 그 커밋으로 바꿔 띄운다. 이미지가 아직 없으면(빌드 중) 아무것도 하지 않고 다음 차례에 다시 본다.
# 밖에서 VM 으로 들어오는 경로가 필요 없다.
set -euo pipefail

repo=${PICKLE_REPO:-/opt/ktc4/repo}
env_file=${PICKLE_ENV:-/etc/ktc4/pickle.env}
branch=${PICKLE_BRANCH:-develop}
current_file=/opt/ktc4/current-sha

exec 9>/run/lock/ktc4-pickle.lock
flock -n 9 || exit 0

git -C "$repo" fetch -q --depth 1 origin "$branch"
sha=$(git -C "$repo" rev-parse FETCH_HEAD)
[[ $sha == "$(cat "$current_file" 2>/dev/null || true)" ]] && exit 0

prefix=$(sed -n 's/^IMAGE_PREFIX=//p' "$env_file")
for name in backend ai web postgres; do
    if ! docker manifest inspect "$prefix/$name:$sha" >/dev/null 2>&1; then
        echo "image $name:$sha not ready"
        exit 0
    fi
done

git -C "$repo" checkout -q --force --detach "$sha"
export IMAGE_TAG=$sha PICKLE_ENV=$env_file
docker compose --env-file "$env_file" -f "$repo/deploy/pickle/compose.yaml" --profile job pull -q postgres backend ai web-files
bash "$repo/deploy/pickle/up.sh"
printf '%s\n' "$sha" > "$current_file"
docker image prune -af --filter until=72h >/dev/null
echo "deployed $sha"
