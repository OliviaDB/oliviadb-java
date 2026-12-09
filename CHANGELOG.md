# Changelog

Notable changes of the artifacts of this repository (`com.olivia-db:oliviadb-client`, the
LangChain4j and Spring AI adapters, the DL/I API for Java, its mapping, Spring Boot starter,
Spring Data module and code generator), in the format of
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/); versions follow
[Semantic Versioning](https://semver.org/) (`oliviadb-spec` `COMPATIBILITY.md` maps them to
server releases and native library ABI versions).

## [Unreleased]

## [0.3.0] - 2026-12-09

### Changed

- The bundled `liboliviadb_dli_jni` library is now licensed under Apache-2.0, like the Java SDK.

## [0.2.3] - 2026-12-07

Version alignment with OliviaDB 0.2.3. No client API changes.

## [0.2.2] - 2026-12-06

Version alignment with OliviaDB 0.2.2. No client API changes.

## [0.2.1] - 2026-12-06

Version alignment with OliviaDB 0.2.1. No client API changes.

## [0.2.0] - 2026-12-06

### Added
- Spring Boot starter: the typed client. With `oliviadb.client.url` (HTTP) or
  `oliviadb.client.native-address` (native protocol over TLS), and `api-key` or `token`,
  `ca-file`, `server-name`, `db-class` (the generated `Db`): the clients, the `Db`, an
  `AggregateTemplate`, an `AggregateTransactionManager` (bean `aggregateTransactionManager`:
  `@Transactional` collects the writes and sends them as one transaction at commit; a failed
  precondition is a `ConcurrencyFailureException`; a write inside another manager's
  transaction or a read-only one is refused), `@AsOf` on a `long` parameter (reads at that
  version), `AggregateRepository` (a base for one aggregate's repository), a health indicator
  (`GET /readyz`, the native connection) and the timer `oliviadb.client.requests`. The starter
  brings `spring-boot-transaction`, so `@Transactional` works without further setup.
- Spring Boot starter: the health indicators follow Spring Boot's switches
  (`management.health.oliviadb.enabled`, `management.health.oliviadb-client.enabled`,
  `management.health.defaults.enabled`); the meters bind to the registry Spring Boot's own
  metrics configuration makes; with DL/I in process and the typed client in one application
  the DL/I `transactionManager` is the default (primary) and the typed client's is
  `@Transactional("aggregateTransactionManager")`.
- Client: `Db.begin()` and `Db.commit(Txn)` (a transaction collected over several calls),
  `Db.observe(RequestObserver)` (each request's operation, outcome and duration).
- Agent state read whole through the server's cursors (spec `server-limits.md` 9):
  `OliviaDbClient.stateListAll`, `stateNamespacesAll`, `stateSearchAll` (lazy iterables
  following each page's `next`) and `stateListPage`, `stateNamespacesPage`, `stateSearchPage`;
  `stateNamespaces` takes an `offset`. The Spring AI adapter (conversation ids, a
  conversation's messages, `delete(filter)`, `topK` above 1000) and the LangChain4j embedding
  store (`removeAll(filter)`, `maxResults` above 1000) read through them, with no limit past
  the largest offset.
- Native client: a `PING` every 60 s through quiet periods (`NativeClient.keepalive(Duration)`),
  as spec `native-protocol.md` section 3 asks, so that the server's `idle_timeout` does not
  close a shared connection; `isClosed()`.
- DL/I API: `DliProgram.callLayout(pcb, json, variant)`, a call site's layout with its source
  text (native library C ABI 16, `oliviadb_call_layout`), in process and through a DL/I server.
- DL/I API: `OliviaDbSystem.registerOlvhash1(module)`, OliviaDB's own randomizing module for
  HDAM and PHDAM databases whose `RMNAME=` module is not registered (the native library
  refuses them otherwise, from C ABI 15); Spring Boot starter:
  `oliviadb.randomizers.[*]=OLVHASH1` (or a module name).
- Maven Central: the mapping, the code generator plugin, the Spring Boot starter and its test
  support, Spring Data and the Spring AI and LangChain4j adapters are published by the release
  job too (flattened POMs for the modules under `dli/`).
- Thread safety, how many instances, closing and reconnecting of `OliviaDbClient`,
  `NativeClient`, `Db`, `Txn`, `Changes`, `OliviaDbSystem` and `DliProgram` are documented in
  the Javadoc.

### Changed
- `OliviaDbClient.stateNamespaces` takes an `offset` (the new argument; the old form stays).
- Spring AI adapter: listings are read in pages of 1000, the server's page limit.
- This release works with OliviaDB server and native library 0.2.0 (C ABI 16); `callLayout`,
  `registerOlvhash1` and client mode need the C ABI versions named in their Javadoc (16, 15, 14).

### Fixed
- Spring Data: the writer's layout is recorded through a DL/I server too. `RegistryLayoutHook`
  registered layouts on the system (`registerLayout`), which a DL/I server refuses, so writes
  in client mode failed; it now gives the class's layout as the call site's layout
  (`callLayout`), with the class's mapping as its source text. `numberOf` takes the program.
- Spring Boot test support: `@OliviaDbTest`'s temporary DL/I store was given to every Spring
  test context of a module that has the test support on its class path, not only to
  `@OliviaDbTest` ones.
- Spring AI adapter: `findConversationIds` and `VectorStore.delete(filter)` asked for 100 000
  items at once, which servers with the page limits of spec `server-limits.md` 9 refuse (422);
  they page their listings and follow the server's cursors.
- `NativeClient`: a client that became unreachable without `close()` stayed connected, because
  its reader thread held it; the threads now hold the connection's parts only and a `Cleaner`
  closes an unreachable client. A failed handshake closes its socket. `close()` tells requests
  in flight "closed by the client".

### Security
- DL/I API for Java: `com.oliviadb.dli.jni.Native` is package-private; its calls go through
  `com.oliviadb.dli.jni.Jni`, whose system and program handles (`Jni.Sys`, `Jni.Prog`) only
  those calls make, so no code can pass a made-up or stale C pointer as a `long` (security
  review SEC-10; the native library also refuses handles not in its registry).
  `OliviaDbSystem` and `DliProgram` are unchanged for applications.
- Native client: the decoders of DESCRIBE and ROWS frames are fuzzed with Jazzer (a nightly
  workflow). Found and fixed: a ROWS node whose depth does not fit an `int` or is deeper than
  its parent allows, a length near `Integer.MAX_VALUE` overflowing the bounds check, a date
  beyond `LocalDate`'s years, overlapping fixed strings, field spans and tail lengths outside
  the data, and a negative trimmed length. Each is now protocol error P01 (or P13) instead of
  an `IndexOutOfBoundsException` or a wrong value.
- Dependencies: Jackson 2.23.0 in every module (Jackson 3.3.0 for Spring AI), AssertJ 3.27.7,
  Maven API 3.9.16 with Guava 33.8.0-jre, which clears the 17 advisories the repository's
  Scorecard listed; OSV reports none for the resolved artifacts.
- `SECURITY.md` names the private reporting link, response times and supported versions.

## [0.1.3] - 2026-12-04

### Fixed
- `com.oliviadb.client.dsl`: an insert of a node whose key has several parts (`[posted:
  timestamp desc, seq: int32]`) wrote the parts in the iteration order of the generated key
  table, a `Map.ofEntries` whose order changes from one JVM run to the next, so about every
  other run sent `seq` where the timestamp belongs and was refused with 422. The level is now
  the parts in their declared order (`spec/path-keys.md`, "Composite keys"), taken from the
  new node's record.

## [0.1.2] - 2026-12-04

### Added
- `com.oliviadb.client.dsl` reads a node written with an older layout of its type by field
  number (`ModelType.adapt`, the table's `numbered`): the writer layout's fields from the native
  descriptor (`NativeClient.layoutFields`) or `GET /v1/layouts/{id}`;
  `SchemaMismatchException` only for a field whose type conflicts, naming it and both types.
- `com.oliviadb.client.dsl` in `oliviadb-client`: the runtime of typed models and queries
  (`oliviadb codegen --lang java`, the specification's `sdk-dsl.md`): `Db` over `OliviaDbClient`
  or `NativeClient`, `get` (with `tree()` where granted), `list`, `lookup`, `search`, `insert`,
  `update`, `delete`, `txn` with `updateChecked` and retries on 412, `getUntyped` and
  `listUntyped`; `Ref`, `Path`, `Twin`, the grant interfaces; `SchemaMismatchException` for a
  node written with a layout the generated code does not know.
- `com.oliviadb.client.dsl` watch: `db.watch(paths).from(..).limit(..).send()` (a batch over
  HTTP) and `.stream()` (the native protocol's stream), each change's sides decoded into the
  models of the watched type and the types under it; `Written.path`.
- `OliviaDbClient.request`: any route of the network API, with the client's retries and failover.

## [0.1.1] - 2026-12-04

### Added
- DL/I client mode (C ABI 14, OliviaDB 0.1.1): `OliviaDbSystem.connect` with `ConnectOptions`,
  `isRemote`, `outcome`, `DliException.LostException`: a program's calls run in an
  `oliviadb-server` that holds the store, beside other programs (the JNI library of the core
  release 0.1.1).
- A README for `oliviadb-client`.

### Changed
- The test server's certificates are end-entity certificates.

## [0.1.0] - 2026-12-03

### Added
- `NativeClient`: the native protocol (reads in rows, writes acknowledged in JSON); over TLS with
  `connectTls` (the JDK's trusted roots or a CA file, the server name checked, ALPN `oliviadb/1` required).
- `oliviadb-client`: the client of OliviaDB's network API (agent memory, paths, agent
  state, native aggregates, change streams; failover over a list of nodes).
- `oliviadb-langchain4j`, `oliviadb-spring-ai`: chat memory and vector stores.
- `oliviadb-dli`: the DL/I API for Java over the native library (JNI), on Maven Central; the
  jar carries `liboliviadb_dli_jni` for Linux x86-64/aarch64 and macOS arm64/x86-64 (AGPL-3.0-only
  or commercial; the jar: `Apache-2.0 AND (AGPL-3.0-only OR LicenseRef-OliviaDB-Commercial)`),
  loaded from there unless `oliviadb.jni.lib` or `OLIVIADB_JNI_LIB` names a file. Segment mapping, the Spring Boot
  starter and its test support, Spring Data OliviaDB, the code generator Maven plugin.

### Changed
- An enum switch over query operators or field types fails with an exception naming the
  value it does not handle, instead of doing nothing.
