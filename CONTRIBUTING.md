# Contributing to OliviaDB for Java

## Build and test

```sh
./check.sh     # Spotless and Checkstyle, then every module built and tested in one Maven build
```

Before a push and before a release the checks run with `OLIVIADB_REQUIRE_LIVE=1 OLIVIADB_IMAGE=<image of the core under test>`: a test that is skipped then makes the run red, unless `tools/allowed-skips.txt` names it with its reason.

The build runs on JDK 21 (the Maven enforcer requires it; Checkstyle and
palantir-java-format need it; the code targets release 17). check.sh selects the JDK itself
(`tools/jdk21.sh`: JAVA_HOME when it is a 21, else on macOS `/usr/libexec/java_home -v 21`
or Homebrew's openjdk@21) and stops without one. The tests need:

* an OliviaDB server for the client and the adapters: `tools/test-server.sh` starts one
  from a Docker image (`OLIVIADB_IMAGE`), a core checkout (`OLIVIADB_CORE`), or uses yours
  (`OLIVIADB_SERVER_URL` with `OLIVIADB_API_KEY` and `OLIVIADB_ADMIN_KEY`);
* the native DL/I library `oliviadb_dli_jni` and `oliviadb-sql-server` for the DL/I
  modules: built from a core checkout (`OLIVIADB_NATIVE`, default `OLIVIADB_CORE`) or given
  as files (`OLIVIADB_JNI_LIB`, `OLIVIADB_SQL_SERVER`);
* `OLIVIADB_IMS_REF` for the tests that compare with the reference runs (skipped without).

Formatting and Checkstyle alone:

```sh
mvn -N spotless:apply                     # format (palantir-java-format) every module's sources
mvn -N spotless:check checkstyle:check    # what check.sh and CI run
```

CI adds typos, the workflow linters and the sign-off check.

## Framework pins

The adapters build against exact framework versions held in properties of their poms
(`langchain4j.version`, `langchain4j.embeddings.version`, `spring-ai.version`); no range is used.
The `adapters-latest` workflow (nightly, and on demand) reads the newest stable release of each
framework from Maven Central, overrides those properties on the command line
(`-Dspring-ai.version=...`, nothing is committed) and runs the two adapter modules' tests. It
only reports: it is not a required check. When it fails, fix the adapter or hold the pin; when it
is green, move the properties in the poms (and the version in the adapter's description) to the
tested release.

## What a change needs

* A test that fails before it and passes after it; tests wait for observable state, never
  for a fixed time.
* Expected behaviour from outside OliviaDB: the network API's specification (`oliviadb-spec`),
  the public DL/I manuals (cite manual and section), the reference runs, the frameworks'
  own documentation and test suites; never from what OliviaDB printed.
* `CHANGELOG.md` updated under "Unreleased" for a user-visible change.
* Signed-off commits (`git commit -s`); pull request titles follow Conventional Commits.
  Contributions are under Apache-2.0 (`LICENSE`).

Report security issues as [`SECURITY.md`](SECURITY.md) says. Everyone taking part follows
the [`CODE_OF_CONDUCT.md`](CODE_OF_CONDUCT.md).
