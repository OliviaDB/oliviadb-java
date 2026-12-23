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
echo "== REUSE compliance"
if command -v reuse >/dev/null 2>&1; then reuse lint
elif command -v uvx >/dev/null 2>&1; then uvx --from 'reuse[charset-normalizer]' reuse lint
else echo "reuse not installed: skipped here (CI runs it)"; fi
. tools/jdk21.sh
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
python3 -m unittest tools/test_free_port.py tools/test_spawn_server.py tools/test_release_version.py
python3 tools/check_deployed_modules.py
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
echo "== Liquibase changelog from the built jar, against a live server"
sh tools/liquibase-jar-test.sh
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
# The jars with a native library carry the licence text and the NOTICE, and the list of the crates
# when the release's natives.sh put it there (OliviaDB/oliviadb#953).
for j in "$d"/oliviadb-dli-*.jar oliviadb-embedded/target/oliviadb-embedded-*.jar; do
  case $j in *-sources.jar|*-javadoc.jar|*-tests.jar) continue ;; esac
  list=$(unzip -Z1 "$j")
  for f in META-INF/LICENSE META-INF/NOTICE; do
    printf '%s\n' "$list" | grep -qx "$f" || { echo "$j lacks $f" >&2; exit 1; }
  done
  if [ -f "$(dirname "$(dirname "$j")")/THIRD_PARTY-NATIVE.md" ] && ! printf '%s\n' "$j" | grep -q -- -slim; then
    printf '%s\n' "$list" | grep -qx META-INF/THIRD_PARTY-NATIVE.md || { echo "$j lacks THIRD_PARTY-NATIVE.md" >&2; exit 1; }
  fi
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
