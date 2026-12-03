# SPDX-License-Identifier: Apache-2.0
# Sourced by check.sh: JAVA_HOME becomes a JDK 21 (the build's pinned version) and its bin
# goes first on PATH, whatever java the shell has; without a JDK 21 check.sh stops. Tried in
# order: JAVA_HOME when it is a 21; on macOS /usr/libexec/java_home -v 21, then Homebrew's
# openjdk@21. CI sets JAVA_HOME with actions/setup-java (java-version 21).
oliviadb_java_version() { # the specification version of the JDK at $1
  "$1/bin/java" -XshowSettings:properties -version 2>&1 | sed -n 's/^ *java\.specification\.version = //p'
}
oliviadb_jdk21() {
  if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ] && [ "$(oliviadb_java_version "$JAVA_HOME")" = 21 ]; then
    return 0
  fi
  if [ "$(uname -s)" = Darwin ]; then
    for h in "$(/usr/libexec/java_home -v 21 2>/dev/null || true)" \
             "$(brew --prefix openjdk@21 2>/dev/null || true)/libexec/openjdk.jdk/Contents/Home"; do
      if [ -n "$h" ] && [ -x "$h/bin/java" ] && [ "$(oliviadb_java_version "$h")" = 21 ]; then
        JAVA_HOME=$h
        return 0
      fi
    done
  fi
  return 1
}
if ! oliviadb_jdk21; then
  echo "check.sh needs a JDK 21: set JAVA_HOME to one (JAVA_HOME=${JAVA_HOME:-unset}; on macOS" >&2
  echo "/usr/libexec/java_home -v 21 and Homebrew's openjdk@21 were tried too)" >&2
  exit 1
fi
export JAVA_HOME
PATH="$JAVA_HOME/bin:$PATH"
export PATH
echo "JDK: $JAVA_HOME ($(oliviadb_java_version "$JAVA_HOME"))"
