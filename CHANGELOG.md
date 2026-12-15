# Changelog

Notable changes of the artifacts of this repository (`com.olivia-db:oliviadb-client`, the
LangChain4j and Spring AI adapters, the DL/I API for Java, its mapping, Spring Boot starter,
Spring Data module and code generator), in the format of
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/); versions follow
[Semantic Versioning](https://semver.org/) (`oliviadb-spec` `COMPATIBILITY.md` maps them to
server releases and native library ABI versions).

## [Unreleased]

## [0.5.2] - 2026-12-15

### Changed

- `sum`, `min` and `max` fold each page's value into one accumulator as the page arrives instead
  of keeping one value per page, so memory stays constant over a long listing; results, errors
  (including a `next` that does not advance) and the UTF-8 byte order of text are unchanged.
  Refs OliviaDB/oliviadb#233

### Fixed

- `oliviadb-otel` is deployed to Maven Central by the release workflow (its POM has the Central release profile),
  and `tools/check_deployed_modules.py` (run by check.sh) fails when a module of the root POM is neither deployed nor
  marked `<!-- not-published -->`. Refs OliviaDB/oliviadb#237.

## [0.5.1] - 2026-12-15

### Fixed

- Typed `min` and `max` of a string field compare pages by code point (the server's UTF-8 byte order), not by
  `String.compareTo` (UTF-16 units: U+10000 sorted before U+E000). Refs OliviaDB/oliviadb#229.
- `sum`, `min` and `max` over a listing stop with an error when the server's `next` does not advance, as the
  Python client does, instead of reading the same page forever. Refs OliviaDB/oliviadb#232.
- Release: `oliviadb-testcontainers` is deployed before the Spring Boot starter that depends on it.

## [0.5.0] - 2026-12-14

### Breaking

- `CanList.grantLimit()` returns `OptionalInt` (empty for no limit) instead of boxed `Integer`; generated index
  methods take `Ref<T>` for reference parts instead of `String`; generated model child listings use `Children<T>`
  (models constructed by hand take `Children.of(list)`). Migration: update call sites and regenerate. Refs
  OliviaDB/oliviadb#92.
- Typed `Db.insert` and `Db.delete` send immediately, returning `Written` like `Db.update`; `Db.Insert` and
  `Db.Delete` are removed. Migration: remove `.send()` and use `insert(collection, node, position)` or
  `deleteIfExists(path)`.
- Generated models: `equals` and `hashCode` cover fields only, ignoring server `path`; a local constructor
  without `path` leaves `path()` null and `node()` throws `IllegalStateException`. Migration: key maps and sets
  by `path()` or `node()`.
- `oliviadb-client` JPMS module name is `com.oliviadb.client` (now via explicit `module-info.java`, with
  `internal` not exported; previously derived as `oliviadb.client`). Migration: update `requires` directives on
  the module path. Refs OliviaDB/oliviadb#103.
- A typed listing's `limit(n)` must be from 1 to 1000 (`IllegalArgumentException` before sending). Migration:
  keep limits in range or handle `IllegalArgumentException`.
- An empty transaction returns a `Written` of version 0 without contacting the server (was 422 on `txnValue` and
  `null` on `commit`). Migration: remove `null` checks on `commit` and check `version() == 0` or empty
  `results()`. Refs OliviaDB/oliviadb#92.
- `txnValue` retries only on 412 for `unchangedSince` / `updateChecked` preconditions (not failed field checks),
  with a short jittered delay; a patch cannot both set and add the same field. Migration: do not rely on retries
  for field-check failures. Refs OliviaDB/oliviadb#92.
- `org.jspecify:jspecify` 1.0.0 is a new compile dependency of `oliviadb-client`; generated packages are
  `@NullMarked` and optional components are `@Nullable`. Migration: regenerate and address any new nullability
  diagnostics in NullAway or Kotlin. Refs OliviaDB/oliviadb#91.
- `aggEraseSubject(aggregate, subject, requestState)` on `NativeClient` and `OliviaDbClient` requires a second
  admin principal's confirmation (first call answers 202 with `request_state`). Migration: pass `null` first,
  then pass the returned `request_state` after another admin confirms.
- Regenerate typed code with the 0.5.0 generator (`oliviadb codegen --lang java`).

### Added

- Typed listing aggregates `db.list(..).sum(F)`, `.min(F)`, and `.max(F)` (`db.list(Note.all()).sum(Note.Fields.amount())`):
  `OrderedField`, `IntegerField`, and `DecimalField` handles generated per stored field the profile shows (`sum`
  only for integer `BigInteger` and exact decimal `BigDecimal` fields, `Optional` when empty, pages combined at
  one `as_of` version). Refs OliviaDB/oliviadb#114.
- Typed queries beyond keys (`native-protocol.md` 4.5, 4.6): `db.list(coll, w -> w.field(v))` and
  `ListReq.count()` with generated `Where` (`CanFilter`), and `db.range(Index.nameRange(..)).from/to/prefix/limit/page/count`
  on non-unique indexes (`LookupPage`). Refs OliviaDB/oliviadb#114.
- Observability, OpenTelemetry, Micrometer, and lifecycle hooks (Refs OliviaDB/oliviadb#111, #158):
  - `Db.instrument(RequestInstrumentation)` for scoped typed-request instrumentation, `OliviaDbClient.Builder.traceparent(Supplier<String>)`
    and `NativeClient.traceparent(Supplier<String>)`, `OliviaDbClient.newTraceparent(sampled)`, `Db.addObserver` /
    `removeObserver` (#92).
  - New module `oliviadb-otel`: `OtelTraceparent.current()` and `OtelRequestInstrumentation` (client spans per
    typed request with error/exception recording).
  - `OliviaDbClient.Builder.onRetry(hook)` (`RetryEvent` with `pathTemplate()`), `NativePool.onReconnect(hook)`
    (`ReconnectEvent`), `NativePool.onRetry(hook)`, and `NativePool` reconnect back-off (50 ms doubling to 2 s,
    jittered; `backoff(initial, max)`).
  - Spring Boot starter: `OliviaDbObservations` (Micrometer `oliviadb.client.request` observations),
    `OliviaDbClientCustomizer` beans, and Micrometer `oliviadb.client.retries` / `oliviadb.client.reconnects`
    counters.
- `Children<T>` component type for generated model child listings (`isRead()`, `next()`, `page()`,
  `Children.of(list)`) and `Path.requireType(typePath, node)` enforced in generated `XPath` and `XColl`
  constructors. Refs OliviaDB/oliviadb#92.
- `Db.put` and `Txn.put` (an update when the node exists, an insert when it does not, in one transaction) with a
  compile-time `CanPut` grant and `Written.op()` reporting `insert` or `update`. Refs
  OliviaDB/oliviadb#115.
- JPMS and `oliviadb-dli` packaging: explicit `module-info.java` for `oliviadb-client` (`com.oliviadb.client`),
  `Automatic-Module-Name` on starter, starter-test, Spring Data, DL/I mapping, and adapters (`com.oliviadb.dli`
  with `Enable-Native-Access: ALL-UNNAMED`), plus `oliviadb-dli` classifiers `slim`, `linux-x86_64`,
  `linux-aarch64`, `macos-aarch64`, and `macos-x86_64`. Refs OliviaDB/oliviadb#103, #135.
- Code-first schemas: `@Aggregate`, `@Child`, `@Key`, `@Field`, `@Index`, `@Profile`, and `SchemaEmitter`
  (`com.oliviadb.client.schema`) emit `.olv` text; `SchemaTools` plans via `oliviadb schema plan` and provides
  opt-in dev-only `deployDev` (`OLIVIADB_DEV_AUTO_DEPLOY=1`); new `oliviadb-maven-plugin` (`oliviadb:schema`).
- `oliviadb-liquibase`: Liquibase extension versioning `.olv` schemas and running guarded data backfills with
  changelog lock and history stored in OliviaDB agent state (fails closed on unreadable plan output, refuses
  rollback).
- `oliviadb-testcontainers`: `OliviaDbContainer` (schema, keys, TLS, ports preserved across `restartWith`,
  `cli`). Refs OliviaDB/oliviadb#119.
- `oliviadb-maven-plugin`, `oliviadb-testcontainers`, and `oliviadb-liquibase` published to Maven Central.
- Optional fields: native protocol descriptor `presence` section (absent fields decode as `null`), nullable
  generated components, `newNode(..)` omitting optional fields, and `clearX()` on patches. Refs
  OliviaDB/oliviadb#148.
- Jackson support: `OliviaDbJacksonModule` (Jackson 2) for `Path` and `Ref`, and Spring Boot starter
  `OliviaDbJacksonAutoConfiguration` registering `OliviaDbJackson3Module` (Boot 4) and `OliviaDbJacksonModule`
  for generated `@JsonValue` / `@JsonTypeInfo` / `@JsonIgnore` models. Refs OliviaDB/oliviadb#112.
- `Db.insertMany(collection, items, chunk, concurrency)`: chunked inserts (one transaction per chunk) with
  per-node outcomes (`InsertedMany`). Refs OliviaDB/oliviadb#117.
- `Db.getAll(paths)` (`POST /v1/aggregates:batchGet`, native route `0x12`, `tree()`, `each(n)`, `asOf(v)`) and
  `db.list(..).include(refGetter, Target::of).send()` (`Included.get(ref)`, `Included.failed()`). Refs
  OliviaDB/oliviadb#116.
- Paging and resumable backfills: `db.next(page)` / `Page.following()`, lazy `all()` and `stream()` on typed
  listings, `Iterable` / `asStream()` on open native watches (Refs OliviaDB/oliviadb#99); `ListReq.pages()` and
  `ListReq.resume(token)` for unpinned resumable backfills (Refs OliviaDB/oliviadb#118).
- Client-side constraint validation on typed writes (`string(n)`, `decimal(p,s)`, integer ranges, `bytes(n)`),
  throwing `InvalidRequestException` with `field()` before sending. Refs OliviaDB/oliviadb#120.
- `OliviaDbException.scope()` and `records()` exposing `txn scope` refusal details without parsing `detail()`.
- `SchemaMismatchException.nodePath()` naming the failing node path (`Customer/C1/Account/A2: ...`). Refs
  OliviaDB/oliviadb#85.
- Cross-language conformance cases (`conformance/value-text.json`) run in tests with a pinned hash. Refs
  OliviaDB/oliviadb#150.
- Asynchronous requests (`sendAsync()`, `OliviaDbClient.requestAsync`, `Db.txnAsync` / `txnValueAsync`,
  multiplexed native futures sending `CANCEL` on cancel; Refs OliviaDB/oliviadb#100) and
  `java.util.concurrent.Flow` change feeds (`NativeDb.watch(..).publisher()`, `HttpDb.watch(..).publisher()`;
  Refs OliviaDB/oliviadb#101).
- Typed transaction field checks (`Txn.check`), bound numeric `add` keys (Refs OliviaDB/oliviadb#87), generated
  `newNode(..)` builders (Refs OliviaDB/oliviadb#89), and `txnValue(f, retries)` (Refs OliviaDB/oliviadb#92).
- DL/I call groups: `Pcb.callGroup` (C ABI 17), `Pcb.callGroupSync` (C ABI 18), and `Pcb.callReads` (C ABI 19).
- Spring Data repositories for typed aggregates (Refs OliviaDB/oliviadb#113); Spring Boot starter
  `oliviadb.client.schema-check` (`off`, `warn` default, `fail`, comparing schema name, version, and `LAYOUTS`
  layout ids against `/v1/data/catalog`; Refs OliviaDB/oliviadb#135), reconnecting native connections, and
  readiness indicator (Refs OliviaDB/oliviadb#134).
- Spring AI adapters: chat memory `saveAll` replaces conversations in one step, and the vector store scales
  server-ranked scores for `similarityThreshold`. Refs OliviaDB/oliviadb#167.
- Spring Data repositories: `@Version` fields map to `unchangedSince` (an `OptimisticLockingFailureException` on a
  conflict), `@CreatedDate`, `@LastModifiedDate`, `@CreatedBy` and `@LastModifiedBy` are filled from optional
  `AuditorAware` and `DateTimeProvider` beans, `findByIdStartingWith` lists a key prefix, and `Window` with
  keyset and offset scroll positions maps to listing continuation tokens; `oliviadb codegen --lang java --spring`
  generates repository interfaces. `save` and `saveAll` insert a new entity (`null` `@Version`, `0` for a primitive, or a
  new `Persistable`) and fail on an existing key with `DuplicateKeyException`. Refs OliviaDB/oliviadb#113.
- Testing: Spring Boot `@ServiceConnection` for `OliviaDbContainer` (`OliviaDbConnectionDetails`), a tenant of its
  own per test (`freshTenant()`, no container restart) and `OliviaDbFixtures.loadNdjson` to seed NDJSON
  operations in atomic batches. Refs OliviaDB/oliviadb#119.

### Changed

- The write lock of a native connection is a `ReentrantLock` so virtual threads are not pinned by a monitor.
  Refs OliviaDB/oliviadb#102.
- Dependency updates: updated Maven build and test dependencies including JUnit 6.1.3, Maven Surefire Plugin
  3.6.1, Maven Source Plugin 3.4.0, Awaitility 4.4.0, Flatten Maven Plugin 1.10.1, Maven Plugin API/Core 3.10.2,
  and Plugin Tools 3.16.0.

### Fixed

- `Txn` is sealed when sent (`Db.commit`, `txn`): adding operations afterwards or committing twice throws
  `IllegalStateException` instead of silently dropping writes. Refs OliviaDB/oliviadb#107.
- Oversized HTTP requests (bodies over 64 K characters sent with `Expect: 100-continue`) throw HTTP 413 instead
  of "outcome unknown". Refs OliviaDB/oliviadb#175.
- Code generated before an enum was widened decodes known members and throws `SchemaMismatchException` (naming
  node path, field, member, and layout) only on nodes holding an unknown member. Refs OliviaDB/oliviadb#85.
- Native tree reads cut by `each` or tree limit no longer fail with protocol error P13 (`Rows.cuts` reads flag
  bit 5 and populates tree JSON `next`). Refs OliviaDB/oliviadb#15, #84.
- `NativeClient` reads `max_frame` and `max_streams` from `READY`: oversize requests fail locally with 413
  without dropping the shared connection, and concurrent requests wait for a slot instead of receiving 429. Refs
  OliviaDB/oliviadb#175, #176.
- `NativeClient.connectTcp` and `connectTls` enforce a connect/handshake timeout (default
  `NativeClient.CONNECT_TIMEOUT`, 30 s, disarmed before starting the reader), and `NativePool` connects without
  holding the slot lock so a silent node does not block failover. Refs OliviaDB/oliviadb#102, #159.
- `OliviaDbClient` retries unfinished requests for `retryFor` (default 15 s) as well as `retries` rounds,
  whichever ends later, to cover failovers. Refs OliviaDB/oliviadb#158.
- `Written.resultsOmitted()` for committed writes whose native reply exceeded `max_frame`: `results()` throws
  `IllegalStateException` naming the commit instead of returning an empty list. Refs OliviaDB/oliviadb#171.
- `NativePool` retries only unsent requests or refusals marked `retryable` (no longer re-sending a write after a
  non-retryable 503 followed by connection close).
- Spring starter, transactions, and adapters: ignore blank client properties, authenticate HTTP health checks,
  refuse negative `@AsOf`, clarify Boot 3 and `NESTED` messages, ignore nested namespaces in adapters, honour
  rollback-only across participating scopes, and preserve suspended aggregate transactions. Refs
  OliviaDB/oliviadb#132, #133, #135, #167.

## [0.4.0] - 2026-12-10

### Breaking

- Generated models take a trailing `Path path` component, and the runtime interface number is 2: code generated by an earlier `oliviadb` is refused when its classes load; regenerate it with the `oliviadb` of this release. The ten-argument `ModelType` constructor is not public any more (use `ModelType.of(..)` with `FieldType`).
- `Db.watch` is gone: a watch is `HttpDb.watch(..).send()` (a batch) or `NativeDb.watch(..).stream()`, on the generated `<Schema>HttpDb` and `<Schema>NativeDb`.
- A native frame with a failing status is an exception (`Ack.status` is always 2xx), and a native request on an ended connection fails as unavailable (not sent: nothing was applied). Failures are `OliviaDbException` subtypes.
- A write that was sent and got no answer ends as `OutcomeUnknownException` and is not sent to another node.

### Changed

- Failures are `OliviaDbException` subtypes (`NotFoundException`, `ConflictException`, `PreconditionFailedException`, `ForbiddenException`, `InvalidRequestException`, `UnavailableException`, `OutcomeUnknownException`) with the problem members `index()`, `existing()`, `grant()`, `limit()`, `field()`, `target()`. Transport failures of `OliviaDbClient` and `NativeClient` are no longer `UncheckedIOException`.
- `OliviaDbClient` no longer sends a write to the next node after it was sent and got no answer (a timeout, a reset): it ends as `OutcomeUnknownException`. Reads and `remember` with a step id still do.
- `NativeClient` requests time out (30 s, `timeout(Duration)`, `withTimeout`); `Ack.status` is always 2xx.
- Typed client: `Db.lookup(Unique)` gives `Optional<LookupHit<R>>`; models read with `tree()` or not no longer carry `isTree` as a component (`Children.isRead`, `Children.page`); a listing without `limit(n)` asks for the profile grant's limit.

### Added

- `NativePool`: a small pool of native connections that connects again after a restart or failover, tries a list of nodes in order, sends a read again and never a write that was sent (issues #51, #52); `NativeTransport`, the interface `Db` takes (a `NativeClient` or a pool).
- Typed client: `FieldType` descriptors and `ModelType.of(..)` builder instead of the ten-argument `ModelType` constructor (now not public); enums implement `Coded` (stored codes written once) (#28); models carry `path()` and `node()` (#32); `HttpDb.watch(..).send()` and `NativeDb.watch(..).stream()` replace `Db.watch`, so a batch over the native protocol does not compile (#36). Runtime interface number 2: regenerate the code with the `oliviadb` of this release.
- `OliviaDbClient.Builder.caFile(Path)`; `OliviaDbClient` is `AutoCloseable`.
- Typed client: `Row` decoder accessors (`DecodeException` names the node and field), `Ref.to`, `Db.txnValue` and `Written.results()`, `ModelType.requireRuntime` (generated code of another runtime interface is refused when it loads).

- Proposals (core `docs/proposals.md`): submit, list, inspect, approve, reject and withdraw an agent's proposed change set (`proposal_submit`, `proposals`, `proposal`... in the native protocol client, route `0x08`).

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
