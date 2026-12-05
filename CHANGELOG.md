# Changelog

Notable changes of the artifacts of this repository (`com.olivia-db:oliviadb-client`, the
LangChain4j and Spring AI adapters, the DL/I API for Java, its mapping, Spring Boot starter,
Spring Data module and code generator), in the format of
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/); versions follow
[Semantic Versioning](https://semver.org/) (`oliviadb-spec` `COMPATIBILITY.md` maps them to
server releases and native library ABI versions).

## [Unreleased]

### Fixed
- Spring AI adapter: `findConversationIds` and `VectorStore.delete(filter)` page their
  listings (1000 a page) instead of asking for 100 000 at once, which servers with the page
  limits of spec `server-limits.md` 9 refuse (422); they follow the server's cursors (below).
  `OliviaDbClient.stateNamespaces` takes an `offset`.

### Security
- DL/I API for Java: `com.oliviadb.dli.jni.Native` is package-private; its calls go through
  `com.oliviadb.dli.jni.Jni`, whose system and program handles (`Jni.Sys`, `Jni.Prog`) only
  those calls make, so no code can pass a made-up or stale C pointer as a `long` (security
  review SEC-10; the native library also refuses handles not in its registry).
  `OliviaDbSystem` and `DliProgram` are unchanged for applications.
- Native client: a ROWS node whose depth does not fit an `int` is protocol error P01; cast,
  it turned negative and indexed the paths above it (`IndexOutOfBoundsException`; found by
  Jazzer, regression input `regression-depth-beyond-int`).

### Added
- DL/I API: `OliviaDbSystem.registerOlvhash1(module)`, OliviaDB's own randomizing module for
  HDAM and PHDAM databases whose `RMNAME=` module is not registered (the native library refuses
  them otherwise, from C ABI 15); Spring Boot starter: `oliviadb.randomizers.[*]=OLVHASH1` (or a
  module name); the reference-suite runner registers it for every module.
- Agent state read whole through the server's cursors (spec `server-limits.md` 9): `OliviaDbClient`
  `stateListAll`, `stateNamespacesAll`, `stateSearchAll` (lazy iterables following each page's
  `next`) and `stateListPage`, `stateNamespacesPage`, `stateSearchPage`. The Spring AI adapter
  (conversation ids, a conversation's messages, `delete(filter)`, `topK` above 1000) and the
  LangChain4j embedding store (`removeAll(filter)`, which asked for 1 000 000 items at once,
  and `maxResults` above 1000) read through them, with no limit past the largest offset.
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
