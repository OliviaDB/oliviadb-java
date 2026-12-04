# Changelog

Notable changes of the artifacts of this repository (`com.olivia-db:oliviadb-client`, the
LangChain4j and Spring AI adapters, the DL/I API for Java, its mapping, Spring Boot starter,
Spring Data module and code generator), in the format of
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/); versions follow
[Semantic Versioning](https://semver.org/) (`oliviadb-spec` `COMPATIBILITY.md` maps them to
server releases and native library ABI versions).

## [Unreleased]

### Added
- Tests: a transaction over two records (two shelves, all or none) through the native
  client's `txn`, which the typed `Db.txn` sends, against a live server whose test profile now
  says `txn scope cross max 4 records` (spec `schema.md` 6.2); the runtime needed no change.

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
