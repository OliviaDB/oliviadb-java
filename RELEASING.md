<!-- SPDX-License-Identifier: Apache-2.0 -->
# Releasing OliviaDB for Java

A release is a tag `vX.Y.Z` on `main`, the same version as the core release it goes with.

It is tagged after the core release has published its GitHub Release (its native libraries come from there), without waiting for the core's images. The workflow first waits for the `ci` run of that commit on `main` (job `ci-green`) and publishes nothing if it did not succeed.

1. `./check.sh` green on `main` against the core release it goes with (`OLIVIADB_CORE`).
2. Set the version to X.Y.Z (the project `<version>` in the root `pom.xml` and in each module's `pom.xml` (the release job checks it against the tag)) and move the `[Unreleased]` section of `CHANGELOG.md`
   to `[X.Y.Z] - YYYY-MM-DD`: the release notes are taken from it. Commit (`git commit -s`).
3. `git tag -s vX.Y.Z -m "OliviaDB for Java X.Y.Z"` and `git push origin vX.Y.Z`.
4. The core's release of the same version must exist first: the jar of `oliviadb-dli` carries
   its JNI libraries for Linux x86-64 and aarch64 and macOS arm64 and x86-64, which
   `tools/natives.sh X.Y.Z` takes from that GitHub Release (checked against its `SHA256SUMS`);
   the release job stops unless the jar has all four.
5. The tag runs `.github/workflows/release.yml`: the jars with sources of every module, the Kafka Connect plugin archive `oliviadb-kafka-connect-<version>-plugin.zip`, `SHA256SUMS` and an SPDX SBOM on a GitHub Release; then on Maven Central (jar, sources, javadoc, GPG signatures) the client `com.olivia-db:oliviadb-client`, the DL/I API `com.olivia-db:oliviadb-dli`, the mapping `oliviadb-dli-mapping`, the code generator plugin `oliviadb-codegen-maven-plugin`, the Spring Boot starter `oliviadb-spring-boot-starter` with `oliviadb-spring-boot-starter-test`, `spring-data-oliviadb` (and their Spring Boot 3.5 builds `oliviadb-spring-boot3-starter`, `oliviadb-spring-boot3-starter-test`, `spring-data-oliviadb-boot3`), the adapters `oliviadb-spring-ai` and `oliviadb-langchain4j`, the test container `oliviadb-testcontainers`, the code-first plugin `oliviadb-maven-plugin` the Liquibase extension `oliviadb-liquibase`, the Flyway migrations `oliviadb-flyway`, the OpenTelemetry module `oliviadb-otel` and the Kafka Connect connectors `oliviadb-kafka-connect`, through the Central Portal when the repository variable `OLIVIADB_MAVEN_PUBLISH` is `true` (job `central`, environment `maven-central`).
6. Check the GitHub Release (archives, `SHA256SUMS`, SBOM) and the registry.

## Maven Central

Set on the repository (done): the secrets `MAVEN_GPG_PRIVATE_KEY` (the armored private key of
"OliviaDB Releases <releases@olivia-db.com>", fingerprint
BDE9DEAFCE013FCAE2CF2D0F4912C7F19F47C2B6, public key on keyserver.ubuntu.com and
keys.openpgp.org), `MAVEN_GPG_PASSPHRASE`, `MAVEN_CENTRAL_USERNAME` and
`MAVEN_CENTRAL_PASSWORD` (a Central Portal user token). Still to do once: the namespace
`com.olivia-db` verified on central.sonatype.com (the domain olivia-db.com), the environment
`maven-central` on the repository, and the variable `OLIVIADB_MAVEN_PUBLISH=true`. The job
publishes automatically (`autoPublish`) once the Portal has validated the bundle; no manual
bootstrap is needed. Every module but `oliviadb-sql-jdbc-test` (tests only) is published; the modules under `dli/` other than `oliviadb-dli` are published with flattened POMs (`flatten-maven-plugin`, mode `ossrh`), so their parent `oliviadb-java-parent` is not.

Locally, the same bundle without signing: `mvn -f oliviadb-client/pom.xml -P release
-Dgpg.skip -DskipTests verify` (and `-f dli/oliviadb-dli/pom.xml` after `tools/natives.sh`; and
`-f dli/pom.xml -pl <the modules of the release job>` after `install` of those two).

Before the release branch is pushed, run `python3 tools/check_carried_entries.py` (after `git fetch origin`):
it lists the entries of the section being released that are also under `Unreleased` of the newest
`next-*` branch. For each, either find its change in the release or remove the entry; confirmed
ones go into `tools/carried-entries-confirmed.txt`. `check.sh` runs it on a `release-*` branch.
