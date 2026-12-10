<!-- SPDX-License-Identifier: Apache-2.0 -->
<p align="center"><img src="docs/assets/logo.png" alt="OliviaDB" width="200"></p>

<h1 align="center">OliviaDB for Java</h1>

<p align="center">
  <a href="https://github.com/OliviaDB/oliviadb-java/actions/workflows/ci.yml"><img alt="CI" src="https://github.com/OliviaDB/oliviadb-java/actions/workflows/ci.yml/badge.svg"></a>
  <a href="https://github.com/OliviaDB/oliviadb-java/releases"><img alt="Release" src="https://img.shields.io/github/v/release/OliviaDB/oliviadb-java?include_prereleases&sort=semver"></a>
  <a href="LICENSE"><img alt="Licence: Apache-2.0" src="https://img.shields.io/badge/licence-Apache--2.0-blue"></a>
  <a href="https://docs.olivia-db.com/"><img alt="Docs" src="https://img.shields.io/badge/docs-docs.olivia--db.com-informational"></a>
  <img alt="Java 17+" src="https://img.shields.io/badge/java-17%2B-orange">
</p>

<p align="center">
  <a href="https://olivia-db.com/">Website</a> ·
  <a href="https://docs.olivia-db.com/">Docs</a> ·
  <a href="CHANGELOG.md">Changelog</a> ·
  <a href="SECURITY.md">Security</a> ·
  <a href="CONTRIBUTING.md">Contributing</a>
</p>

The Java client of OliviaDB's network API, the LangChain4j and Spring AI adapters, and the
DL/I API for Java with its Spring Boot starter and Spring Data module. Apache-2.0
(`LICENSE`).

## Quick start

A server from the core image, its generated API key and certificate (in a trust store for
Java), and the client (`com.olivia-db:oliviadb-client:0.4.0` on Maven Central; here built from
this repository, so the example runs with plain `java`):

```sh
docker run -d --name oliviadb -p 8443:8443 -v oliviadb-data:/data ghcr.io/oliviadb/oliviadb:0.4.0
until curl -fsk https://localhost:8443/readyz; do sleep 1; done
docker cp oliviadb:/data/tls/server.pem oliviadb-ca.pem
keytool -importcert -noprompt -alias oliviadb -file oliviadb-ca.pem -keystore oliviadb-ca.p12 -storetype PKCS12 -storepass changeit
export OLIVIADB_API_KEY=$(docker exec oliviadb cat /data/api-key)
git clone https://github.com/OliviaDB/oliviadb-java && cd oliviadb-java
mvn -q -f oliviadb-client/pom.xml install -DskipTests
mvn -q -f oliviadb-client/pom.xml dependency:build-classpath -Dmdep.outputFile=cp.txt
cat > QuickStart.java <<'JAVA'
import com.oliviadb.client.Fact;
import com.oliviadb.client.OliviaDbClient;
import java.net.URI;
import java.util.List;

public class QuickStart {
    public static void main(String[] args) {
        OliviaDbClient db = OliviaDbClient.builder(URI.create("https://localhost:8443"))
                .apiKey(System.getenv("OLIVIADB_API_KEY"))
                .build();
        db.remember("t1", "Ann works at Acme.", "ann-1", List.of("Ann"), List.of(new Fact("Ann", "employer", "Acme")));
        System.out.println(db.recall("Where does Ann work?", 300).text());
        System.out.println(db.path("ENTITY=Ann").path("facts").get(0).path("value").asText()); // Acme
    }
}
JAVA
java -Djavax.net.ssl.trustStore=../oliviadb-ca.p12 -Djavax.net.ssl.trustStorePassword=changeit \
  -cp "oliviadb-client/target/oliviadb-client-0.4.0.jar:$(cat oliviadb-client/cp.txt)" QuickStart.java
```

`OliviaDbClient.builder(List.of(nodeA, nodeB))` takes every node of a high-availability
pair and follows the primary; `.sslContext(...)` replaces the trust store properties.
The DL/I API, the starter and Spring Data: [`docs/java.md`](docs/java.md),
[`docs/spring-data.md`](docs/spring-data.md).

## Native protocol

`com.oliviadb.client.NativeClient` speaks OliviaDB's native protocol: one long-lived
connection (TCP, TLS or a Unix socket) carrying many requests at once, from several threads.
Reads come back in rows (each node's key and value bytes, decoded only when a field is read);
writes are acknowledged in JSON (the HTTP route's status and answer); agent memory and state
stay on HTTP (`OliviaDbClient`).

```java
// TLS (the image's native port, OLIVIADB_NATIVE=1); caFile for its self-signed certificate.
NativeClient.TlsOptions tls = new NativeClient.TlsOptions().caFile(Path.of("oliviadb-ca.pem"));
try (NativeClient db = NativeClient.connectTls("localhost", 7655, tls, "token", apiKey)) {
    for (NativeClient.Node n : db.get("Shelf/s1", Map.of("tree", "true")).nodes()) {
        System.out.println(n.desc().typeName() + " " + n.str(n.desc().field("label")));
    }
}
```

## Typed models and queries

`com.oliviadb.client.dsl` is the runtime of the source set `oliviadb codegen --lang java`
generates from a schema (the specification's `sdk-dsl.md`): the schema's types as records, paths
built from keys, and requests that take them and end with `send()`, over HTTP or the native
protocol. An operation the profile does not grant does not compile.

```java
// oliviadb codegen bank.olv --lang java --out src/main/java --package com.example.bank
var db = new BankDb(OliviaDbClient.builder(uri).apiKey(key).build());   // or a NativeClient or a NativePool
Customer c = db.get(Customer.key("42")).tree().send();
db.txn(t -> {
    t.update(Customer.key("42").account("1001"), a -> a.addBalance(new BigDecimal("-10.00")));
    t.update(Customer.key("42").account("1002"), a -> a.addBalance(new BigDecimal("10.00")));
});
Optional<Customer> owner = db.lookup(Index.cardByPan("5500000000000004")).send();
```

A model keeps the path the answer named for it: `entry.path()`, and `entry.node()` for the typed
path, so a child read in a tree can be addressed (`db.delete(entry.node())`).

A watch is a batch of changes over HTTP and a stream over the native protocol, and the generated
classes keep them apart: `BankHttpDb.watch(..).send()` and `BankNativeDb.watch(..).stream()` (both
generated for a profile that grants a watch). `watch(..).send()` over a native connection does not
compile.

Over the native protocol, a service that outlives server restarts takes a pool instead of one
connection: it opens connections when requests need them, replaces one that ended, tries the
nodes in order (the new primary after a failover), sends a read again once and never a write
that was sent and got no answer (that is an `OutcomeUnknownException`: read before you write again).

```java
try (var pool = NativePool.tcp(List.of("db1:7000", "db2:7000"), "token", key, 4)) {
    var db = new BankNativeDb(pool);
    ...
}
```

## What is here

| Directory | What | Licence |
|---|---|---|
| `oliviadb-client/` | `com.olivia-db:oliviadb-client`, the client of OliviaDB's network API (memory, paths, agent state, native aggregates, change streams; failover over a list of nodes) | Apache-2.0 (`LICENSE`) |
| `adapters/langchain4j/`, `adapters/spring-ai/` | LangChain4j and Spring AI memory backed by OliviaDB | Apache-2.0 |
| `dli/` | the DL/I API for Java over the native library (JNI), segment mapping, the Spring Boot starter and its test support, Spring Data OliviaDB, the code generator Maven plugin, the JDBC tests of the SQL projection | Apache-2.0 (`LICENSE`) |
| `docs/` | `java.md` (DL/I API, starter, mapping), `spring-data.md` | as the part they describe |

Everything in this repository is Apache-2.0 (`LICENSE`); `dli/` binds to the DL/I native library of the OliviaDB core, which is Apache-2.0 too. The published jar `com.olivia-db:oliviadb-dli` contains that native library and is `Apache-2.0` as a whole ([its README](dli/oliviadb-dli/README.md)). OliviaDB Enterprise is a separate commercial product; the name "OliviaDB" is not licensed by Apache-2.0 (the core's `TRADEMARKS.md`).

The network client's contract is the network API of the specification repository
(`oliviadb-spec`, `oliviadb-api.openapi.json`); the DL/I modules' contract is the C ABI of the
native library (`oliviadb_dli.h`, ABI version checked at load). `COMPATIBILITY.md` in
`oliviadb-spec` lists which versions work together.

## Checks

`./check.sh` checks formatting (Spotless, palantir-java-format) and Checkstyle, then builds
every module in one Maven build (`pom.xml`) and runs all tests:

* the client and the adapters against a live server (`tools/test-server.sh`):
  `OLIVIADB_SERVER_URL` with `OLIVIADB_API_KEY` (and `OLIVIADB_ADMIN_KEY`); or `OLIVIADB_IMAGE=<image>`, a
  Docker image of OliviaDB given a certificate made by the script; otherwise `OLIVIADB_CORE`
  (default `../oliviadb`, a clone beside this repository), from which `oliviadb-server` is built with cargo;
* the DL/I modules against the native library `oliviadb_dli_jni` and the SQL server
  `oliviadb-sql-server`, built with cargo in `OLIVIADB_NATIVE` (the repository that builds
  `oliviadb-dli-ffi`; default `OLIVIADB_CORE`) or given as files (`OLIVIADB_JNI_LIB`, `OLIVIADB_SQL_SERVER`).
  The library is per platform: build it on the platform the tests run on.
* With `OLIVIADB_IMS_REF` (a directory holding the reference runs) the tests that compare with
  them run; without it they are skipped.

The artifacts run on Java 17 or later; the build runs on JDK 21 (the Maven enforcer
requires it; check.sh selects one, `tools/jdk21.sh`) and Maven.

## Licence

Apache-2.0 (`LICENSE`, `NOTICE`). The OliviaDB core is Apache-2.0 too; OliviaDB Enterprise is a
separate commercial product. The Apache License does not give rights to the name or the logo
"OliviaDB" (its section 6): see `TRADEMARKS.md` of the core repository.
