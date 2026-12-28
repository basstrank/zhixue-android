#!/bin/sh
set -eu
cd "$(dirname "$0")"
export POSTGRES_PASSWORD=$(openssl rand -hex 18)
export MAIN_DB_PASSWORD=$POSTGRES_PASSWORD
export SECRET_KEY=$(openssl rand -hex 32)
db=$(docker run --rm --pull never -d --network none --tmpfs /var/lib/postgresql/data:rw,size=128m -e POSTGRES_PASSWORD -e POSTGRES_DB=test_fixture postgres:15-alpine)
trap 'docker stop -t 2 "$db" >/dev/null' EXIT
for i in $(seq 1 24); do docker exec "$db" pg_isready -h 127.0.0.1 -U postgres -d test_fixture >/dev/null && break; sleep 0.4; done
docker run --rm --pull never --network "container:$db" --tmpfs /tmp -v "$PWD/test_course_start.py:/fixture.py:ro" -e ENV=dev -e STORAGE_BACKEND=postgres -e MAIN_DB_HOST=127.0.0.1 -e MAIN_DB_NAME=test_fixture -e MAIN_DB_PORT=5432 -e MAIN_DB_USER=postgres -e MAIN_DB_PASSWORD -e SECRET_KEY -e CORS_ORIGINS='["https://fixture.invalid"]' -e PYTHONPATH=/srv/backend --entrypoint python "$1" -B /fixture.py
