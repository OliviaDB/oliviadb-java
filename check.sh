#!/bin/sh
# SPDX-License-Identifier: Apache-2.0
# Everything this repository checks: formatting (Spotless, palantir-java-format) and
# Checkstyle over every module, then in one Maven build: the network client and the
# framework adapters against a live OliviaDB server (tools/test-server.sh), and the DL/I
# modules (JNI binding, mapping, Spring Boot starter, Spring Data, code generator, JDBC
# against the SQL projection) against the native library.
#
# The native library and the SQL server come from the repository that builds
# oliviadb-dli-ffi (OLIVIADB_NATIVE, default OLIVIADB_CORE, default ../oliviadb), or are
# given as files: OLIVIADB_JNI_LIB and OLIVIADB_SQL_SERVER. OLIVIADB_IMS_REF (the reference runs) turns on
# the tests that compare with them; they are skipped without it.
# Reference suites that need Fast Path or HALDB run only with the enterprise JNI library
# (OLIVIADB_JNI_LIB=.../liboliviadb_dli_jni_enterprise.*); with the core library they are
# skipped and reported, or fail when OLIVIADB_ENTERPRISE=1 and OLIVIADB_REQUIRE_REF=1. The
# JDBC test builds its database with the ul1 suite's LOAD step through the DL/I API.
set -eu
cd "$(dirname "$0")"
# OLIVIADB_REQUIRE_LIVE=1 (the runs before a push and before a release): a test that is skipped for
# want of a server, an image or a library makes the run red. tools/allowed-skips.txt names the skips
# that stay, each with its reason; tools/check_skips.py compares the output of this script with it.
if [ "${OLIVIADB_REQUIRE_LIVE:-}" = 1 ]; then
  : "${OLIVIADB_IMAGE:?OLIVIADB_REQUIRE_LIVE=1 needs OLIVIADB_IMAGE, an image of OliviaDB built from the core under test}"
  if [ -z "${OLIVIADB_SKIP_LOG:-}" ]; then
    python3 -m unittest tools/test_check_skips.py
    find . -type d -path '*/target/surefire-reports' -prune -exec rm -rf {} +
    _log=$(mktemp)
    _rc=$(mktemp)
    { rc=0; OLIVIADB_SKIP_LOG=$_log sh ./check.sh 2>&1 || rc=$?; echo "$rc" >"$_rc"; } | tee "$_log"
    rc=$(cat "$_rc")
    [ "$rc" != 0 ] || python3 tools/check_skips.py "$_log" . || rc=1
    rm -f "$_log" "$_rc"
    exit "$rc"
  fi
else
  echo "check.sh: without OLIVIADB_REQUIRE_LIVE=1 a test without its server, image or library is skipped"
fi
echo "== REUSE compliance"
if command -v reuse >/dev/null 2>&1; then reuse lint
elif command -v uvx >/dev/null 2>&1; then uvx --from 'reuse[charset-normalizer]' reuse lint
else echo "reuse not installed: skipped here (CI runs it)"; fi
. tools/jdk21.sh
# At release preparation (a release-* branch): no CHANGELOG entry of the next trunk was carried into the
# section being released without its change (tools/check_carried_entries.py).
python3 -m unittest tools/test_check_carried_entries.py
# The release SBOM describes the built packages (tools/release-sbom.py, OliviaDB/oliviadb#1123).
python3 -B tools/test_release_sbom.py
case "$(git rev-parse --abbrev-ref HEAD)" in release-*) git fetch -q origin && python3 tools/check_carried_entries.py ;; esac
echo "== style (Spotless, Checkstyle)"
# The first Maven call of a fresh machine fetches its plugins: one lost request ("No plugin found
# for prefix 'spotless'") is tried again, with -U so that the cached failure is not reused.
update=
for try in 1 2 3; do
  # shellcheck disable=SC2086 # empty or -U
  mvn -B -q $update -N validate spotless:check checkstyle:check && break
  [ "$try" = 3 ] && exit 1
  echo "attempt $try failed: again in 30 s"
  update=-U
  sleep 30
done
python3 -m unittest tools/test_free_port.py tools/test_spawn_server.py tools/test_release_version.py tools/test_check_large_files.py tools/test_release_guard.py tools/test_check_api_docs.py
python3 tools/check_large_files.py
python3 tools/check_deployed_modules.py
java tools/CheckApiDocs.java --stats
. tools/test-server.sh
if [ -z "${OLIVIADB_JNI_LIB:-}" ] || [ -z "${OLIVIADB_SQL_SERVER:-}" ]; then
  OLIVIADB_NATIVE=${OLIVIADB_NATIVE:-${OLIVIADB_CORE:-../oliviadb}}
  T=${OLIVIADB_NATIVE_TARGET:-$OLIVIADB_NATIVE/target}
  cargo build -q --release --manifest-path "$OLIVIADB_NATIVE/Cargo.toml" --target-dir "$T" -p oliviadb-dli-jni -p oliviadb-embedded-jni -p oliviadb-sql
  case "$(uname -s)" in Darwin) ext=dylib ;; *) ext=so ;; esac
  OLIVIADB_JNI_LIB=$T/release/liboliviadb_dli_jni.$ext
  OLIVIADB_SQL_SERVER=$T/release/oliviadb-sql-server
fi
# The embedded aggregates (OliviaDB/oliviadb#212): its JNI library is built beside the DL/I one, and the tests of
# oliviadb-embedded fail, not skip, without it.
if [ -z "${OLIVIADB_EMBEDDED_LIB:-}" ]; then
  OLIVIADB_EMBEDDED_LIB=$(dirname "$OLIVIADB_JNI_LIB")/liboliviadb_embedded_jni.${OLIVIADB_JNI_LIB##*.}
fi
export OLIVIADB_EMBEDDED_LIB OLIVIADB_REQUIRE_EMBEDDED=1
export OLIVIADB_JNI_LIB OLIVIADB_SQL_SERVER
# The typed client tests of the Spring Boot starter need the test server: required, not skipped.
export OLIVIADB_REQUIRE_SERVER=1
# The jar of dli/oliviadb-dli carries the library for this platform (BundledLibraryTest loads
# it from there in a JVM without OLIVIADB_JNI_LIB); the release job puts every platform's there.
case "$(uname -s)" in Darwin) os=macos ;; *) os=linux ;; esac
case "$(uname -m)" in arm64|aarch64) arch=aarch64 ;; *) arch=x86_64 ;; esac
rm -rf dli/oliviadb-dli/natives
mkdir -p "dli/oliviadb-dli/natives/$os-$arch"
cp "$OLIVIADB_JNI_LIB" "dli/oliviadb-dli/natives/$os-$arch/liboliviadb_dli_jni.${OLIVIADB_JNI_LIB##*.}"
export OLIVIADB_REQUIRE_NATIVE_JAR=1
mvn -B -q install
echo "== Javadoc examples compile"
_excp=$(mktemp -d)
mvn -B -q dependency:copy-dependencies -DoutputDirectory="$_excp" -DincludeScope=runtime -pl oliviadb-client,oliviadb-embedded,oliviadb-otel,oliviadb-testcontainers,dli/oliviadb-dli,adapters/langchain4j,adapters/spring-ai
_cp=$(find oliviadb-client/target oliviadb-embedded/target oliviadb-otel/target oliviadb-testcontainers/target dli/oliviadb-dli/target adapters/langchain4j/target adapters/spring-ai/target "$_excp" -maxdepth 1 -name '*.jar' ! -name '*-sources.jar' ! -name '*-javadoc.jar' ! -name '*-tests.jar' ! -name '*-slim.jar' ! -name 'original-*.jar' | paste -sd: -)
java tools/CheckApiDocs.java --stats --compile-examples "$_cp"
rm -rf "$_excp"
echo "== Liquibase changelog from the built jar, against a live server"
sh tools/liquibase-jar-test.sh
# The newest release a user may bring (README, "Dependency").
LIQUIBASE_VERSION=5.0.5 sh tools/liquibase-jar-test.sh
echo "== Java modules"
# The client has a module descriptor (module-info.java) and runs on the module path.
deps=$(mktemp -d)
mvn -B -q -pl oliviadb-client dependency:copy-dependencies -DoutputDirectory="$deps" -DincludeScope=runtime
sh tools/check-jpms.sh "$(ls "$PWD"/oliviadb-client/target/oliviadb-client-*.jar | grep -v -e sources -e javadoc | head -1)" "$deps"
rm -rf "$deps"
# The DL/I jar: the slim jar has no library, the jar of this platform's classifier has only its library
# (OliviaDB/oliviadb#135).
d=dli/oliviadb-dli/target
[ "$(unzip -l "$d"/oliviadb-dli-*-slim.jar | grep -c ' native/')" = 0 ] || { echo "slim jar holds a library" >&2; exit 1; }
unzip -l "$d/oliviadb-dli-$(sed -n 's|.*<version>\(.*\)</version>.*|\1|p' dli/oliviadb-dli/pom.xml | head -1)-$os-$arch.jar" | grep -q "native/$os-$arch/liboliviadb_dli_jni" ||
  { echo "no $os-$arch jar with the library" >&2; exit 1; }
# Every jar a release publishes carries the licence text and the NOTICE, the sources and javadoc
# jars too (OliviaDB/oliviadb#953, #1081): the jars of every module but the two that are not
# published, built as the release builds them (without signatures). A native jar carries the list
# of the crates when the release's natives.sh put it there.
mvn -B -q -P release -Dgpg.skip -DskipTests package
jars=0
for j in $(find . -path '*/target/*.jar' ! -path './examples/*' ! -path './dli/oliviadb-sql-jdbc-test/*' ! -path '*/target/*/*' ! -name 'original-*'); do
  jars=$((jars + 1))
  list=$(unzip -Z1 "$j")
  for f in META-INF/LICENSE META-INF/NOTICE; do
    printf '%s\n' "$list" | grep -qx "$f" || { echo "$j lacks $f" >&2; exit 1; }
  done
  case $j in
    *-sources.jar | *-javadoc.jar | *-slim.jar) ;;
    */oliviadb-dli-* | */oliviadb-embedded-*)
      if [ -f "$(dirname "$(dirname "$j")")/THIRD_PARTY-NATIVE.md" ]; then
        printf '%s\n' "$list" | grep -qx META-INF/THIRD_PARTY-NATIVE.md || { echo "$j lacks THIRD_PARTY-NATIVE.md" >&2; exit 1; }
      fi ;;
  esac
done
[ "$jars" -ge 45 ] || { echo "only $jars jars found: sources or javadoc jars are missing" >&2; exit 1; }
for f in LICENSE NOTICE; do
  unzip -Z1 oliviadb-kafka-connect/target/oliviadb-kafka-connect-*-plugin.zip | grep -qx "[^/]*/$f" || { echo "the Kafka Connect archive lacks $f" >&2; exit 1; }
done
# The other jars are automatic modules with a name of their own (an explicit one: the file name is not one).
for j in dli/oliviadb-dli:com.oliviadb.dli dli/oliviadb-dli-mapping:com.oliviadb.dli.mapping \
  dli/oliviadb-spring-boot-starter:com.oliviadb.spring dli/oliviadb-spring-boot-starter-test:com.oliviadb.spring.test \
  dli/spring-data-oliviadb:com.oliviadb.data dli/oliviadb-spring-boot3-starter:com.oliviadb.spring \
  dli/oliviadb-spring-boot3-starter-test:com.oliviadb.spring.test dli/spring-data-oliviadb-boot3:com.oliviadb.data adapters/langchain4j:com.oliviadb.langchain4j adapters/spring-ai:com.oliviadb.springai; do
  dir=${j%%:*} want=${j##*:}
  jar=$(ls "$dir"/target/*.jar | grep -v -e sources -e javadoc -e tests -e slim -e -linux- -e -macos- | head -1)
  unzip -p "$jar" META-INF/MANIFEST.MF | tr -d '\r' | grep -qx "Automatic-Module-Name: $want" ||
    { echo "$jar: no Automatic-Module-Name: $want" >&2; exit 1; }
done
echo "check.sh: all passed"
