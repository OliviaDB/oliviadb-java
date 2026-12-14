#!/bin/sh
# SPDX-License-Identifier: Apache-2.0
# The client's module descriptor (OliviaDB/oliviadb#103) on the module path: a module that
# requires com.oliviadb.client compiles and runs against the jar and its dependencies, the exported
# packages are readable and `internal` is not. Usage: tools/check-jpms.sh CLIENT_JAR DEPS_DIR
set -eu
jar=$1 deps=$2
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
mp="$jar:$deps"
javac -d "$out" --module-path "$mp" --module-source-path "$(dirname "$0")/jpms" --module com.oliviadb.jpmsapp
java --module-path "$out:$mp" --module com.oliviadb.jpmsapp/com.oliviadb.jpmsapp.Main
jar --describe-module --file "$jar" | grep -E '^com\.oliviadb\.client@[^ ]+ jar:' >/dev/null
java --module-path "$mp" --validate-modules
echo "check-jpms: ok"
