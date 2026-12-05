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
. tools/jdk21.sh
echo "== style (Spotless, Checkstyle)"
mvn -B -q -N validate spotless:check checkstyle:check
python3 -m unittest tools/test_free_port.py  # the test server's port (tools/free_port.py)
. tools/test-server.sh
if [ -z "${OLIVIADB_JNI_LIB:-}" ] || [ -z "${OLIVIADB_SQL_SERVER:-}" ]; then
  OLIVIADB_NATIVE=${OLIVIADB_NATIVE:-${OLIVIADB_CORE:-../oliviadb}}
  T=${OLIVIADB_NATIVE_TARGET:-$OLIVIADB_NATIVE/target}
  cargo build -q --release --manifest-path "$OLIVIADB_NATIVE/Cargo.toml" --target-dir "$T" -p oliviadb-dli-jni -p oliviadb-sql
  case "$(uname -s)" in Darwin) ext=dylib ;; *) ext=so ;; esac
  OLIVIADB_JNI_LIB=$T/release/liboliviadb_dli_jni.$ext
  OLIVIADB_SQL_SERVER=$T/release/oliviadb-sql-server
fi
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
echo "check.sh: all passed"
