<!-- SPDX-License-Identifier: Apache-2.0 -->
<p align="center"><img src="docs/assets/logo.png" alt="OliviaDB" width="200"></p>

<h1 align="center">OliviaDB for Java</h1>

<p align="center">
  <a href="https://github.com/OliviaDB/oliviadb-java/actions/workflows/ci.yml"><img alt="CI" src="https://github.com/OliviaDB/oliviadb-java/actions/workflows/ci.yml/badge.svg"></a>
  <a href="https://github.com/OliviaDB/oliviadb-java/releases"><img alt="Release" src="https://img.shields.io/github/v/release/OliviaDB/oliviadb-java?include_prereleases&sort=semver"></a>
  <a href="LICENSE"><img alt="Licence: Apache-2.0" src="https://img.shields.io/badge/licence-Apache--2.0-blue"></a>
  <a href="https://api.reuse.software/info/github.com/OliviaDB/oliviadb-java"><img alt="REUSE status" src="https://api.reuse.software/badge/github.com/OliviaDB/oliviadb-java"></a>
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

[OliviaDB](https://olivia-db.com) is the next-generation database for the agentic enterprise, where business
applications and AI agents operate on the same transactional data. This is its Java client: your own classes
as business records, ACID transactions, queries, history and change streams, with a Spring Boot starter and
Spring Data. Agent memory and the LangChain4j and Spring AI adapters are here too, and the DL/I API for
mainframe data. Apache-2.0
(`LICENSE`).

## Quick start

You write two classes and a program that saves an account, withdraws money in a transaction and is
refused when the balance would go below zero. You need Java 17 or later, Maven and Docker.

`pom.xml`: the client, its annotation processor (it writes the typed constants `Account_`) and the plugin
that writes the schema from the classes.

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <groupId>com.example</groupId>
  <artifactId>bank</artifactId>
  <version>1.0</version>
  <properties>
    <maven.compiler.release>17</maven.compiler.release>
    <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
    <oliviadb.version>0.7.1</oliviadb.version>
  </properties>
  <dependencies>
    <dependency>
      <groupId>com.olivia-db</groupId>
      <artifactId>oliviadb-client</artifactId>
      <version>${oliviadb.version}</version>
    </dependency>
  </dependencies>
  <build>
    <plugins>
      <plugin>
        <groupId>org.apache.maven.plugins</groupId>
        <artifactId>maven-compiler-plugin</artifactId>
        <version>3.16.0</version>
        <configuration>
          <annotationProcessorPaths>
            <path>
              <groupId>com.olivia-db</groupId>
              <artifactId>oliviadb-client</artifactId>
              <version>${oliviadb.version}</version>
            </path>
          </annotationProcessorPaths>
        </configuration>
      </plugin>
      <plugin>
        <groupId>com.olivia-db</groupId>
        <artifactId>oliviadb-maven-plugin</artifactId>
        <version>${oliviadb.version}</version>
        <configuration>
          <schemaName>bank</schemaName>
          <schemaVersion>1</schemaVersion>
          <outputFile>schema.olv</outputFile>
          <classes>
            <class>bank.Account</class>
            <class>bank.Posting</class>
          </classes>
        </configuration>
      </plugin>
      <plugin>
        <groupId>org.codehaus.mojo</groupId>
        <artifactId>exec-maven-plugin</artifactId>
        <version>3.6.3</version>
        <configuration>
          <mainClass>bank.App</mainClass>
        </configuration>
      </plugin>
    </plugins>
  </build>
</project>
```

The classes are in `src/main/java/bank/`. An aggregate is a root object with its key; a child belongs to one
parent and is stored with it. `funds` is a condition the server checks on a write that asks for it. The
profile says what the program may do. The `number` of a `@Field` is the field's identity in the stored data:
never reuse one.

`Account.java`:

```java
package bank;

import com.oliviadb.client.model.Children;
import com.oliviadb.client.schema.Aggregate;
import com.oliviadb.client.schema.ChildCollection;
import com.oliviadb.client.schema.Condition;
import com.oliviadb.client.schema.Field;
import com.oliviadb.client.schema.Key;
import com.oliviadb.client.schema.Profile;
import java.math.BigDecimal;

@Aggregate
@Condition(name = "funds", value = "after balance >= 0", raises = InsufficientFunds.class)
@Profile(
        name = "app",
        service = "dev",
        settings = {"consistency strong", "idempotency keep 1d"},
        grants = {"get Account/{id}/**", "insert Account", "update Account/{id}", "insert Account/{id}/Posting"})
public class Account {
    @Key(type = "string(12)")
    String number;

    @Field(number = 1, type = "string(80)")
    String owner;

    @Field(number = 2, type = "decimal(12,2)")
    BigDecimal balance;

    @ChildCollection
    Children<Posting> postings;

    Account() {}

    Account(String number, String owner, BigDecimal balance) {
        this.number = number;
        this.owner = owner;
        this.balance = balance;
    }
}
```

`Posting.java`:

```java
package bank;

import com.oliviadb.client.schema.Child;
import com.oliviadb.client.schema.Field;
import com.oliviadb.client.schema.Key;
import java.math.BigDecimal;

@Child(parent = Account.class, unique = true)
public record Posting(
        @Key(type = "string(36)") String ref,
        @Field(number = 1, type = "decimal(12,2)") BigDecimal amount) {}
```

`InsufficientFunds.java`:

```java
package bank;

import com.oliviadb.client.model.Refusal;

/** What the condition {@code funds} raises when it refuses a write. */
public class InsufficientFunds extends RuntimeException {
    public InsufficientFunds(Refusal refusal) {
        super("insufficient funds", refusal.cause());
    }
}
```

`App.java`:

```java
package bank;

import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.model.EntityDb;
import com.oliviadb.client.model.Tx;
import java.math.BigDecimal;
import java.net.URI;
import java.util.ArrayList;

public final class App {
    public static void main(String[] args) {
        String url = System.getenv().getOrDefault("OLIVIADB_URL", "https://localhost:8443");
        try (var client = OliviaDbClient.builder(URI.create(url))
                .apiKey(System.getenv("OLIVIADB_API_KEY"))
                .caFile(java.nio.file.Path.of("server.pem"))
                .build()) {
            run(EntityDb.open(client, "bank", 1, Account.class, Posting.class));
        }
    }

    static void run(EntityDb db) {
        var accounts = db.repository(Account.class);
        var ann = db.ref(Account.class, "A-1"); // an address: nothing is read yet

        db.insert(new Account("A-1", "Ann", new BigDecimal("100.00")));

        Account account = accounts.get(ann);
        account.owner = "Ann Baker";
        db.save(account); // refused if somebody else changed the account since it was read

        db.runTxn(tx -> {
            withdraw(tx, db, new BigDecimal("30.00"), "p-1");
        });
        try {
            db.runTxn(tx -> {
                withdraw(tx, db, new BigDecimal("500.00"), "p-2");
            });
        } catch (InsufficientFunds refused) {
            System.out.println("refused: " + refused.getMessage());
        }

        Account read = accounts.get(ann, Account_.POSTINGS);
        var postings = new ArrayList<String>();
        for (Posting p : read.postings) {
            postings.add(p.ref() + " " + p.amount());
        }
        System.out.println(read.owner + " " + read.balance + " " + postings);
    }

    static void withdraw(Tx tx, EntityDb db, BigDecimal amount, String ref) {
        var ann = db.ref(Account.class, "A-1");
        tx.increment(ann, Account_.BALANCE, amount.negate());
        tx.require(ann, Account_.FUNDS); // balance >= 0 after the transaction, or nothing is written
        tx.insertUnder(ann, new Posting(ref, amount.negate()));
    }
}
```

Write the schema from the classes, start a server that has it (with a new key for the principal `dev`),
take the certificate it made and run the program. `docker rm -f oliviadb` removes the server with its data.

```sh
mvn -B -q compile oliviadb:schema
export OLIVIADB_API_KEY=$(openssl rand -hex 24)
docker run -d --name oliviadb -p 127.0.0.1:8443:8443 \
  -e OLIVIADB_API_KEY -e OLIVIADB_PRINCIPAL=dev -e OLIVIADB_DEMO=0 \
  -e OLIVIADB_SCHEMA=/schema.olv -v "$PWD/schema.olv:/schema.olv:ro" \
  ghcr.io/oliviadb/oliviadb:0.7.1
until docker cp oliviadb:/data/tls/server.pem server.pem 2>/dev/null &&
  curl -fs --cacert server.pem -o /dev/null https://localhost:8443/readyz; do sleep 0.5; done
mvn -B -q compile exec:java
```

It prints:

```text
refused: insufficient funds
Ann Baker 70.00 [p-1 -30.00]
```

[Ten minutes to a first object](https://docs.olivia-db.com/latest/sdk2/java/start/) explains every step and
shows the server without Docker (`oliviadb dev`).

The DL/I API, the starter and Spring Data: [`docs/java.md`](docs/java.md),
[`docs/spring-data.md`](docs/spring-data.md).

## Memory and state for agents

The same server and client keep what an agent learns, beside the business data. It needs no schema. Save this
as `src/main/java/QuickStart.java` in the project above and run it, against the same server:

```sh
mvn -B -q compile dependency:build-classpath -Dmdep.outputFile=cp.txt
java -cp "target/classes:$(cat cp.txt)" QuickStart
```

```java
import com.oliviadb.client.Fact;
import com.oliviadb.client.OliviaDbClient;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;

public class QuickStart {
    public static void main(String[] args) {
        OliviaDbClient db = OliviaDbClient.builder(URI.create("https://localhost:8443"))
                .apiKey(System.getenv("OLIVIADB_API_KEY"))
                .caFile(Path.of("server.pem"))
                .build();
        db.remember("t1", "Ann works at Acme.", "ann-1", List.of("Ann"), List.of(new Fact("Ann", "employer", "Acme")));
        System.out.println(db.recall("Where does Ann work?", 300).text());
        System.out.println(db.path("ENTITY=Ann").path("facts").get(0).path("value").asText()); // Acme
    }
}
```

## Certificates and high availability

Give the client the certificate of a server that signed its own: the PEM file (`.caFile(Path.of("server.pem"))`,
the same option as the native client's `TlsOptions.caFile`), a trust store of the JVM
(`-Djavax.net.ssl.trustStore=...`) or an `SSLContext` (`.sslContext(...)`). `OliviaDbClient.builder(List.of(nodeA,
nodeB))` takes every node of a high-availability pair and follows the primary.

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

`connectTls` and `NativePool.tls` take the time to wait as a last argument (`Duration`, 30 s by default): it
bounds the connect, the TLS handshake and the protocol handshake of each node, so a node that accepts the
connection and says nothing is given up after that time (OliviaDB/oliviadb#296).

## Your classes as the model

Read and write objects of your own classes, with no generated code. Guides: [ten minutes to a first object](https://docs.olivia-db.com/latest/sdk2/java/start/), and Spring Boot, Quarkus and Kotlin, on [the model's pages](https://docs.olivia-db.com/latest/sdk2/).

## Typed models and queries

`com.oliviadb.client.dsl` is the runtime of the source set `oliviadb codegen --lang java`
generates from a schema (the specification's `sdk-dsl.md`): the schema's types as records, paths
built from keys, and reads that take them and end with `send()`, over HTTP or the native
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
path, so a child read in a tree can be addressed (`db.delete(entry.node())`). A tree read has at most 1000 nodes: when the server cut it, `Children.isRead()` is false and `isCut()` true for the child lists (an empty list is then not "no children"), and `next()` says where each cut listing goes on. A `put` writes the whole node: an optional field that is `null` is cleared. Typed inserts,
updates and deletes run immediately and return `Written`. Typed transactions can check field
values and bind an atomic increment as the key of a later insert; see
[typed transactions](oliviadb-client/README.md#typed-transactions).

`db.txn(f)` and `txnValue(f)` run `f` again after a failed `unchangedSince` or `updateChecked`, so
`f` **may run several times** (`t.attempt()` is the number of the run, from 1; `txnValue(f,
retries)` sets how often, `0` for one run): keep mail, files and metrics out of it. `t.get` is a
plain read of the newest version, not part of the transaction. `txnAsync` and `txnValueAsync` run
`f` on a thread of their own, not of the JVM's common pool, or on the `Executor` you give them
(`txnValueAsync(f, retries, executor)`); a read inside `f` blocks that thread. A transaction that
committed but whose answer left the per-operation results out (`results_omitted`) returns
normally; `Bound.value()` then throws `OliviaDbException.OutcomeUnknownException` (committed, not
to be sent again). A typed path must name its type, and a write cannot address an ordered child by
position (`Twin.at(n)`): both are refused with `IllegalArgumentException`; give `Twin.ord(...)`.

`watch(..).stream()` is the change stream, the same on `BankHttpDb` and `BankNativeDb` (both
generated for a profile that grants a watch); over HTTP `watch(..).send()` also reads one batch,
which does not compile over a native connection.

Over the native protocol, a service that outlives server restarts takes a pool instead of one
connection: it opens connections when requests need them, replaces one that ended, tries the
nodes in order (the new primary after a failover), sends a read again once and never a write
that was sent and got no answer (that is an `OutcomeUnknownException`: read before you write again).
Concurrent callers share the connection attempt for their slot without holding a monitor.
TCP connect and TLS/native handshake reads have 10-second timeouts, separate from request timeouts.

```java
try (var pool = NativePool.tcp(List.of("db1:7000", "db2:7000"), "token", key, 4)) {
    var db = new BankNativeDb(pool);
    ...
}
```

For Java modules, the network client jar has the stable module name `com.oliviadb.client`.
See [the client README](oliviadb-client/README.md#install) for the module-path setup.

Generated Java packages use JSpecify nullness; use the SDK's transitive `org.jspecify:jspecify`
dependency when compiling them. See [model nullability](oliviadb-client/README.md#model-nullability).

Typed requests support [`sendAsync()` and async transactions](oliviadb-client/README.md#asynchronous-requests)
over HTTP and native connections. An ambiguous write is never retried.

[Flow change feeds](oliviadb-client/README.md#flow-change-feeds) use native watches
for a live tail or HTTP batches for demand-driven catch-up.

**Models as JSON.** `OliviaDbJacksonModule` (Jackson 2; the starter registers the Jackson 3 one) writes and reads
the generated models: a `Path` and a `Ref` as their text, a variant with its discriminator, the children of a
model as an array when it was read with its subtree and as `null` when it was not. A model written is the
model read back, so `@RequestBody Customer` works. The module is found by `findAndRegisterModules()`
(OliviaDB/oliviadb#267).

Typed listings support lazy snapshot iteration (`all()` and `stream()`). An open native
watch supports for-each and a stream view. See [listing and watching](oliviadb-client/README.md#listing-and-watching).

A change stream waits for the server's acknowledgement: `NativeClient.changes` and `OliviaDbClient.changeStream` return after it, and the typed `watch(..).stream()` has `startPosition()` and `startConfirmed()`. Against a server older than 0.6 the start is unconfirmed (no position, `start_confirmed` false) and the stream behaves as before; the [typed clients page](https://docs.olivia-db.com/latest/typed-clients/) has the same for the four clients.

A listing takes `ListReq.descending()` (reverse key order), `ListReq.from(parts)` (inclusive start key) and `ListReq.after(Cursor)` with `Page.cursor()`. A server certificate the client does not trust is an `UnavailableException`: the request did not reach the server, not retryable.

## What is here

| Directory | What | Licence |
|---|---|---|
| `oliviadb-client/` | `com.olivia-db:oliviadb-client`, the client of OliviaDB's network API (memory, paths, agent state, native aggregates, change streams; failover over a list of nodes) | Apache-2.0 (`LICENSE`) |
| `oliviadb-embedded/` | `com.olivia-db:oliviadb-embedded`, the aggregate engine in the JVM (`Embedded`, `EmbeddedClient`) for tests and tools with no server process ([its README](oliviadb-embedded/README.md)) | Apache-2.0 (`LICENSE`) |
| `oliviadb-testcontainers/` | `com.olivia-db:oliviadb-testcontainers`, `OliviaDbContainer` (Testcontainers 2) and `OliviaDbServer` (ephemeral server process, no Docker) | Apache-2.0 (`LICENSE`) |
| `oliviadb-maven-plugin/` | `com.olivia-db:oliviadb-maven-plugin`, Maven code-generation plugin for `.olv` schemas (`oliviadb:generate`) | Apache-2.0 (`LICENSE`) |
| `oliviadb-otel/` | `com.olivia-db:oliviadb-otel`, OpenTelemetry tracing and metrics integration for `OliviaDbClient` and `NativeClient` | Apache-2.0 (`LICENSE`) |
| `oliviadb-liquibase/` | `com.olivia-db:oliviadb-liquibase`, [Liquibase extension](oliviadb-liquibase/README.md) for `.olv` schema versioning (`deploySchema`), guarded backfills (`backfillField`), and changelog lock/history in OliviaDB agent state | Apache-2.0 (`LICENSE`) |
| `oliviadb-flyway/` | `com.olivia-db:oliviadb-flyway`, [Flyway migrations](oliviadb-flyway/README.md): `DeploySchemaMigration` (plan first, breaking changes refused) and `BackfillMigration` (guarded, resumable); Flyway's history stays in its JDBC database | Apache-2.0 (`LICENSE`) |
| `oliviadb-kafka-connect/` | `com.olivia-db:oliviadb-kafka-connect`, [Kafka Connect sink and source connectors](oliviadb-kafka-connect/README.md): `OliviaDbSinkConnector` writes topic records into aggregates (`PUT`, delete on tombstone or marker) and `OliviaDbSourceConnector` publishes the change stream to Kafka topics | Apache-2.0 (`LICENSE`) |
| `adapters/langchain4j/`, `adapters/spring-ai/` | LangChain4j and Spring AI memory backed by OliviaDB | Apache-2.0 |
| `dli/` | the DL/I API for Java over the native library (JNI), segment mapping, `oliviadb-cobol4j`, the Spring Boot starter and its test support, [Spring Data for typed aggregates and DL/I](dli/spring-data-oliviadb/README.md), the code generator Maven plugin, the JDBC tests of the SQL projection | Apache-2.0 (`LICENSE`) |
| `docs/` | `java-model.md` (classes as the model), `java.md` (DL/I API, starter, mapping), `spring-data.md`, `spring-aggregates.md`, `spring-boot-versions.md` | as the part they describe |

Everything in this repository is Apache-2.0 (`LICENSE`); `dli/` binds to the DL/I native library of the OliviaDB core, which is Apache-2.0 too. The published jar `com.olivia-db:oliviadb-dli` contains that native library and is `Apache-2.0` as a whole ([its README](dli/oliviadb-dli/README.md)). OliviaDB Enterprise is a separate commercial product; the name "OliviaDB" is not licensed by Apache-2.0 (the core's `TRADEMARKS.md`).

The network client's contract is the network API of the specification repository
(`oliviadb-spec`, `oliviadb-api.openapi.json`); the DL/I modules' contract is the C ABI of the
native library (`oliviadb_dli.h`, ABI version checked at load). `COMPATIBILITY.md` in
`oliviadb-spec` lists which versions work together.

## Loading many rows with the typed layer

`V2Db.insertMany(rows)` takes `V2Db.Row`s of a draft and the keys of its node, and
`insertManyAuto(drafts, Entry.TYPE, parents)` nodes whose last key part the server assigns.
**It is not one transaction**: the rows are cut into transactions of at most `chunk` (default 100),
each all or none, and the first that fails stops the rest. For all or nothing use `transaction`.

```java
var answer = db.insertMany(rows, V2Db.InsertOptions.DEFAULT.withIdempotencyKey("load-2026-12-25"));
if (!answer.allInserted()) {
    answer.transactions().forEach(System.out::println); // committed, replayed, refused, unknown, not sent
}
```

With an idempotency key the call can be run again after a lost connection: with the same key, rows
and `chunk`, what committed is replayed and the rest runs, so no row is stored twice, also not with
assigned keys. Other rows or another `chunk` under the key are refused (409
`idempotency-conflict`). The rows are then also cut where the root changes. If the server still
refuses a transaction as too large, the call stops and `advice()` says how to go on. The profile
must say `idempotency keep`, and a repeat is safe only within that time. Without a key a repeat
after a failure inserts again.

## Testing

`com.olivia-db:oliviadb-testcontainers` has `OliviaDbContainer`, a Testcontainers 2 module: the server with your
schema and keys, a client of each protocol per principal, `restartWith`, `cli`, restart-free `freshTenant`,
NDJSON fixtures and a Spring Boot `@ServiceConnection`. Three ways to a server in a test (the core's
[testing page](https://docs.olivia-db.com/latest/testing/) has the details):

```java
// 1. A container: data survives restartWith(...), for tests of a schema's evolution.
@Container static OliviaDbContainer db = new OliviaDbContainer("ghcr.io/oliviadb/oliviadb:0.7.1")
        .withSchema(Path.of("src/main/resources/ledger.olv"))
        .withKey("teller", Map.of());

// 2. An ephemeral container (server 0.6.0 or newer): the same, with the store in a temporary directory,
//    no syncs, thrown away when the server ends. restartWith is refused.
@Container static OliviaDbContainer fast = new OliviaDbContainer("ghcr.io/oliviadb/oliviadb:0.7.1")
        .withSchema(Path.of("src/main/resources/ledger.olv"))
        .withKey("teller", Map.of())
        .ephemeral();
```

The host ports are random (20000-29999) and the Docker container has no name unless you say so; a CI that assigns
ports or names gives them: `.withPorts(21100, 21101)` (HTTP, native; on 127.0.0.1), or `.withPortRange(21100, 21200)`
to pick both from a range, and `.withName("ledger-it-1")` (`docker create --name`). Call them before the container
starts.

3. **In process (no server, no Docker):** `com.olivia-db:oliviadb-embedded` runs the aggregate engine
   directly in the JVM (`Embedded.open(schema)`, `store.freshTenant("teller")`, passed to generated
   `new LedgerDb(embeddedClient)`; see [oliviadb-embedded/README.md](oliviadb-embedded/README.md)).
   When a change stream or agent memory/state is also needed without Docker, use `OliviaDbServer`
   from `oliviadb-testcontainers` against the release `oliviadb-server` binary.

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
