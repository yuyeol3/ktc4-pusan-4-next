#!/usr/bin/env bash
# pickle VM(또는 로컬)에서 스택을 띄운다. 이미지는 미리 있어야 한다(빌드 또는 docker load, docs/deployment-pickle.md).
# 운영 deploy.sh 와 같은 순서다: backend 가 Flyway 를 끝낸 뒤 db/schema.sql, db/rag.sql 을 넣고 ai, 화면 파일, web 순으로 띄운다.
set -euo pipefail

here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "$here/../.." && pwd)
env_file=${PICKLE_ENV:-$here/pickle.env}
test -f "$env_file" || { echo "환경 파일이 없습니다: $env_file (pickle.env.example 을 복사)" >&2; exit 1; }

set -a
# shellcheck disable=SC1090
source "$env_file"
set +a

compose=(docker compose --env-file "$env_file" -f "$here/compose.yaml")

"${compose[@]}" up -d --wait postgres redis
"${compose[@]}" up -d --wait backend
"${compose[@]}" exec -T postgres psql -1 -v ON_ERROR_STOP=1 -U "$DB_USERNAME" -d "$DB_NAME" < "$repo/db/schema.sql"
"${compose[@]}" exec -T postgres psql -1 -v ON_ERROR_STOP=1 -U "$DB_USERNAME" -d "$DB_NAME" < "$repo/db/rag.sql"
"${compose[@]}" up -d --wait ai
"${compose[@]}" run --rm --no-deps web-files
"${compose[@]}" up -d web
echo "up: http://localhost:${WEB_PORT:-8080}"
