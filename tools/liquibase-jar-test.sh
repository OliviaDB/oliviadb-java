#!/bin/sh
# SPDX-License-Identifier: Apache-2.0
# A Liquibase changelog (deploySchema, then backfillField) run by Liquibase's own command line
# with the BUILT jar of oliviadb-liquibase, against a live oliviadb-server and a real `oliviadb`
# CLI: the extension as a user gets it, not through the test classes.
#
# Needs a server binary and the CLI (OLIVIADB_SERVER_BIN, OLIVIADB_CLI: tools/test-server.sh sets
# them when it builds the core) and the jar (mvn install ran: check.sh runs this after it).
# LIQUIBASE_VERSION=<version> runs it with another Liquibase than the one it is built against, as a
# user may have one (compatibility only: nothing of Liquibase is shipped).
#
# The server serves a schema file Liquibase replaces; a running server has no call that
# replaces its schema, so the script restarts it on the new file between the two contexts.
set -eu
cd "$(dirname "$0")/.."
if [ -z "${OLIVIADB_SERVER_BIN:-}" ] || [ -z "${OLIVIADB_CLI:-}" ]; then
  echo "liquibase-jar-test: SKIPPED, OLIVIADB_SERVER_BIN and OLIVIADB_CLI are not set (a server built from the core)" >&2
  exit 0
fi

W=$(mktemp -d)
PID=
trap 'rc=$?; { [ -z "$PID" ] || kill "$PID" 2>/dev/null; }; wait "$PID" 2>/dev/null || true; rm -rf "$W"; exit $rc' EXIT
JAR=$(ls oliviadb-liquibase/target/oliviadb-liquibase-*.jar | grep -v -e sources -e javadoc -e tests | head -1)
mvn -B -q ${MAVEN_REPO:+-Dmaven.repo.local=$MAVEN_REPO} -pl oliviadb-liquibase ${LIQUIBASE_VERSION:+-Dliquibase.version=$LIQUIBASE_VERSION} dependency:build-classpath -Dmdep.outputFile="$W/cp.txt" -Dmdep.includeScope=test
CP="$JAR:$(cat "$W/cp.txt")"
R=oliviadb-liquibase/src/test/resources
mkdir -p "$W/schemas" "$W/jar-run"
cp $R/schemas/bank-v1.olv "$W/bank.olv"
cp $R/schemas/bank-v2.olv "$W/schemas/bank-v2.olv"
cp $R/jar-run/changelog.yaml "$W/jar-run/changelog.yaml"
sha() { printf %s "$1" | (sha256sum 2>/dev/null || shasum -a 256) | cut -d' ' -f1; }
PORT=$(python3 tools/free_port.py)
openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:P-256 -nodes -days 2 -subj /CN=localhost \
  -addext "subjectAltName=DNS:localhost,IP:127.0.0.1" -addext "basicConstraints=critical,CA:FALSE" \
  -keyout "$W/server.key" -out "$W/server.pem" 2>/dev/null
cat > "$W/config.json" <<JSON
{"listen": "127.0.0.1:$PORT", "dir": "data", "schema": "bank.olv",
 "tls": {"cert": "server.pem", "key": "server.key"},
 "api_keys": [{"sha256": "$(sha lq-key)", "tenant": "acme", "principal": "migrator", "profiles": ["read", "memory"]}]}
JSON
URL="https://localhost:$PORT"
start() {
  (cd "$W" && exec "$OLIVIADB_SERVER_BIN" --config config.json 2>>server.log) &
  PID=$!
  i=0
  until curl -fsS --cacert "$W/server.pem" "$URL/healthz" >/dev/null 2>&1; do
    i=$((i + 1)); [ $i -gt 600 ] && { echo "no answer from the server"; cat "$W/server.log"; exit 1; }
    sleep 0.1
  done
}
stop() { kill "$PID"; wait "$PID" 2>/dev/null || true; PID=; }
api() { curl -fsS --cacert "$W/server.pem" -H "Authorization: Token lq-key" -H 'Content-Type: application/json' "$@"; }
lq() { # context
  java -cp "$CP" liquibase.integration.commandline.LiquibaseCommandLine \
    --search-path="$W" --changelog-file=jar-run/changelog.yaml \
    --url="oliviadb:$URL?caFile=$W/server.pem&cli=$OLIVIADB_CLI&schemaFile=$W/bank.olv" \
    --password=lq-key --contexts="$1" update
}

start
for c in 1 2 3; do
  api -X POST "$URL/v1/aggregates/Customer/C$c" -d "{\"fields\":{\"name\":\"n$c\"}}" >/dev/null
  for a in 1 2 3; do
    api -X POST "$URL/v1/aggregates/Customer/C$c/Account/A$a" -d "{\"fields\":{\"balance\":\"$c$a.50\"}}" >/dev/null
  done
done
# The schema half: replaces the schema file (bank.olv) after planning it against the deployed one.
lq schema
grep -q "schema bank version 2" "$W/bank.olv" || { echo "FAIL: the schema file was not replaced"; exit 1; }
# The running server still has version 1; restart on the file Liquibase wrote.
stop; start
lq data
for c in 1 2 3; do
  for a in 1 2 3; do
    v=$(api "$URL/v1/aggregates/Customer/C$c/Account/A$a" | python3 -c 'import json,sys; f=json.load(sys.stdin)["fields"]; print(f["balance"], f["balance_v2"])')
    [ "$v" = "$c$a.50 $c$a.5000" ] || { echo "FAIL C$c/A$a: $v"; exit 1; }
  done
done
# A second run is a no-op: both changesets are in Liquibase's history in the server.
out=$(lq "schema,data" 2>&1)
echo "$out" | grep -Eq '^Run: +0$' || { echo "FAIL: the second run was not a no-op: $out"; exit 1; }
echo "liquibase-jar-test: passed"
