# Changelog

Notable changes of the artifacts of this repository (`com.olivia-db:oliviadb-client`, the
LangChain4j and Spring AI adapters, the DL/I API for Java, its mapping, Spring Boot starter,
Spring Data module and code generator), in the format of
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/); versions follow
[Semantic Versioning](https://semver.org/) (`oliviadb-spec` `COMPATIBILITY.md` maps them to
server releases and native library ABI versions).

## [Unreleased]

## [0.7.1] - 2026-12-29

`oliviadb-embedded` and `oliviadb-dli` of this release carry the 0.7.1 core: see the
[release notes](https://docs.olivia-db.com/latest/release-notes/)
and [upgrading to 0.7.1](https://docs.olivia-db.com/latest/upgrade-0.7.1/).

### Fixed

- The native client's timeout now covers the time before a request is on the wire. A call waiting for
  a stream (`max_streams` requests in flight) or for another request to be written waited without
  limit; it now fails with `UnavailableException` ("timed out before the request was sent"). A write
  the server does not read ends the connection when the timeout passes.
- A write whose thread was interrupted while it waited for the answer threw `IllegalStateException`,
  although the server may have applied it. It now throws `OutcomeUnknownException` (HTTP and native),
  and the thread stays interrupted. An interrupted read throws as before.
- A transaction, `save`, `update`, `insert` or `delete` that the server committed is no longer reported
  as failed when a returned value cannot be read (an enum value the class does not know, a converter or a
  constructor that throws): a caller who repeated it made the change twice. The call returns, every receipt
  has its version, and `receipt.value()` (`Bound.value()` in the typed layer) throws the `DecodeException`,
  which says that the change is committed and must not be repeated. The object that was saved is stale.
  `txnResult` and a repeat under your own key answer as for a readable transaction.
- Every read of a reference to a node whose key holds `:` (`urn:isbn:1`, a time) failed with
  "key text has the raw character ':'", and so did the replay of a keyed `runTxn` that wrote such
  a key. Key text now keeps `:` as the server writes it; `%3A`, which earlier clients wrote, is
  still read, and text you stored compares unequal to the new form. Refs OliviaDB/oliviadb#344
- Once a copy of a write was answered 504 `outcome-unknown` or got no answer, retries that
  subsequently give up on 503/429/401 or transport failures now end as `OutcomeUnknownException`
  with the last refusal in its text (including `remember` with `step_id`, keyed writes, and
  transactions with an `idempotency_key` over sync and async HTTP and native transports). Refs
  OliviaDB/oliviadb#1230.
- An operation added after the transaction was sent is refused (`IllegalStateException`), as in API 1
  (`V2Db`). Refs OliviaDB/oliviadb#107
- `statePut` sends the revision guard as `expected_version`, the name every server release reads;
  the argument stays `expectedRevision`.

### Refused in words: a broken page cursor, an empty key

- `oliviadb-client`: document UTC microsecond precision for `Instant` on `timestamp` fields across
  `dsl.Values`, `dsl.FieldType.TIMESTAMP`, `v2.Codecs.TIMESTAMP`, and `oliviadb-client/README.md`
  (`dsl` and `model` refuse sub-microsecond nanoseconds with `IllegalArgumentException` when encoding
  before sending—truncate with `ChronoUnit.MICROS`—while `v2.Codecs.TIMESTAMP` keeps six-digit
  formatting for 0.7 compatibility). Refs OliviaDB/oliviadb#363
- `oliviadb-testcontainers`: `OliviaDbContainer.withSchema` now accepts several `.olv` files (by
  calling `withSchema(Path)` repeatedly or `withSchema(Path, Path...)`, joined in order; the same
  overload was added to `restartWith`), and `withKey` allows registering several keys for the same
  `(tenant, principal)` with `keys(principal)`, `keys(tenant, principal)`, `key(tenant, principal)`,
  `httpWithKey(apiKey)`, and `connectWithKey(apiKey)` while keeping `key(principal)`, `http(principal)`,
  and `connect(principal)` on the first key. Refs OliviaDB/oliviadb#359

- A profile's settings are checked when the schema is written: a statement the schema language
  does not have (`txn scope cross max 100` without `records`) is refused by the program that declares
  it, not by the server at its start.
- A grant whose path ends wrong for its verb (`update Customer/{id}/Order`, `list Customer/{id}`) is
  refused when the schema is written (the annotation classes and the Maven plugin), in the words the
  server uses at its start.
- Spring Boot starter (Boot 3 and 4): `oliviadb.client.retry-for` and `oliviadb.client.timeout` set how
  long a request that was not done is tried again and how long one request may take, on the HTTPS client
  and the native pool; unset, the defaults are as before. Editors get the `oliviadb.client.*`
  properties from the starter's configuration metadata.
- A page cursor belongs to its listing. Its text carries a mark (`ol1.`) and a checksum of the listing
  (parent, node, index and its values, `from` and `to`, order, condition) and of itself. A cursor of
  another listing, and a text that was cut, changed or made up, is refused before anything is sent:
  `InvalidCursorException` (`com.oliviadb.client.model`, an `IllegalArgumentException`;
  `com.oliviadb.client.v2`, a `WireException`). A web service answers 400. Listings of
  `com.oliviadb.client.v2` still take the cursors 0.7.0 gave out. A 0.7.0 client does not read a new
  cursor: during a rolling upgrade, send the pages of one walk to one version. The checksum is no
  signature.
- The typed model's `Ref` gives its target's key with `keys()`, as the other SDKs do. Refs
  OliviaDB/oliviadb#332.
- A key part that is empty is refused before anything is sent. A read with an empty key was answered
  as a listing (403 about listing).

### Added: - `save`, `update` and `delete` of the typed model take an `ifVersion`: the write happens only if the node was not
  written since a version the caller read earlier, such as the `ETag` of a former request. A node
  written since it, deleted and made again, or a version older than the server keeps is a
  concurrent update; a transaction run again keeps the caller's version. The version is that of
  the read, not a counter of the node: hand it back as it came. Refs OliviaDB/oliviadb#332.
keyed one-node writes on the embedded database

`EmbeddedClient` now takes a one-node write under an idempotency key or a transaction handle
(`requestKeyed`, `requestHandled`), which it refused before: a repeat under a key answers the stored
result, as over HTTP. The engine keeps no receipts, so it refuses a handle and says so.

### Deprecated: a keyed child that says neither unique nor duplicate

0.7 declares such a child `duplicate` and now says so when the schema is emitted; 0.8 will declare it
`unique`. Write the one you mean (`unique = true` or `duplicate = true`).

A child below a node that is not unique can no longer be sent with an unclear path: inside one
transaction, inserting it below a node inserted in that transaction is refused with a message that
says what to do.

### Fixed: children that share a key

A node of a child that is not `unique` (the default), or has no key, has an address of its own: it is
read, listed, looked up, changed and deleted at that address, and a `Ref` names it. Before, a hit of
an index failed to parse, saving or deleting such a node was refused (422), and so was inserting a
child without a key.

### Changed: the schema goal says why a value of several parts is refused

A field whose class is a record (or a class) of your own with several parts is refused with a message
that says it is not a field type, instead of "give its type".

### Fixed: `listBy` with no value for the last part of an index

`listBy(field)`, and `listBy(fields, values)` with one value fewer than fields, failed with 422 (or,
on a text field, listed only the empty text). They now read the index: every value, or those between
`from` and `to`.
### API 2 `Find.answer`, code-first validation and replaced HTTP clients

- `com.oliviadb.client.v2.Find.answer` reads both the canonical `shape=v2` answer (`items`/`node`)
  and the deprecated v1 shape (`results`/`root`). Refs OliviaDB/oliviadb#565
- `SchemaEmitter.emit` throws `SchemaException` for a class with `@Key` or `@Field` members that is
  not marked as a node, and for classes of which none is an `@Aggregate`, instead of leaving them
  out without a word. Unmarked values and `@Projection` classes in the list are accepted as before.
  Refs OliviaDB/oliviadb#627
- `OliviaDbClient` shuts down a replaced `HttpClient` as soon as its in-flight requests finish,
  instead of holding its connections open until garbage collection. Refs OliviaDB/oliviadb#1010

### Changed: `oliviadb-flyway` names Jackson

- `oliviadb-flyway` declares `jackson-databind` (2.23.0) itself, so that an application does not run on
  the older Jackson that `flyway-core` asks for. Where Maven still picks that one, import
  `com.fasterxml.jackson:jackson-bom` 2.23.0. Refs OliviaDB/oliviadb#975

### Fixed: a test server whose port was taken

- `OliviaDbServer` starts again on other ports, up to three times, when a port it chose was taken before the
  server bound it; with a range of just two ports it fails at once and says so.

### `state_delete` of one visibility

- `stateDelete(namespace, key, prefix, visibility)` says which of your two documents of one key,
  `private` or `tenant`, to delete. A server before 0.7.1 refuses it with a 422 and deletes nothing.
  Refs OliviaDB/oliviadb#1195

- `StoreDamagedException.path()`: the directory or file of a damaged store that the library names. Refs OliviaDB/oliviadb#1053.

### Fixed: a native image of a starter application

- A GraalVM native image of an application with the Spring Boot starter failed at start with a missing
  reflection registration: the ahead-of-time processing now adds the constructors of the `Db` bean,
  which the starter calls by reflection. Refs OliviaDB/oliviadb#975

### README examples run as written

- The LangChain4j and Spring AI adapter READMEs give the Maven dependency as XML and a complete
  program as the first example. CI puts each in a new project and runs it.
  Refs OliviaDB/oliviadb#1187

### A refused resend keeps the outcome unknown

- A write under an idempotency key whose first copy got no answer, and whose second copy the
  server refuses (a 503 that is not retryable, say), throws `OutcomeUnknownException` over HTTP,
  not the refusal: the first copy may have been applied. Refs OliviaDB/oliviadb#659

### A cut watch stream

- `OliviaDbClient.events` raises a retryable `UnavailableException` when the connection is cut, instead
  of `UncheckedIOException`, as the change streams do. Refs OliviaDB/oliviadb#1167

### `txnResult` against an older server

- A server before 0.7 is `NotSupportedException` whatever its refusal says: the client reads the
  capability `txn.idempotency-lookup` instead of the answer's text. A 0.6.13 server answered a
  plain 422. Refs OliviaDB/oliviadb#1193

### Variants in the class model

- The cases of a `variant on` as the permitted subclasses of a sealed `@Aggregate` or `@Child` type:
  `@Case`, `@UnknownCase`, `@Discriminator`, `discriminator` and `discriminatorNumber`, repositories
  of a case, `changeCase`, `OtherCaseException`; `SchemaEmitter` writes the variant. Refs
  OliviaDB/oliviadb#634

### The release's SBOM

- The SPDX document of a release describes the packages of the release: each with its checksums,
  the runtime dependencies it declares, and the native libraries it holds with the crates linked
  into them. It no longer lists what is in the repository checkout (test pins, workflows). Refs
  OliviaDB/oliviadb#1123

### Results and change records

- `Twin.at(n)` is deprecated: a position names another node after a concurrent insert or delete.
  Name the child by its ordinal. Refs OliviaDB/oliviadb#352
- Typed node keys: `nodeKey(Note.Key.TYPE, Note.Key::fromWire)` on a result and on a change record,
  and `Txn.lastStep()` for the place of a step's result. Refs OliviaDB/oliviadb#356
- `outcome()` on a result of a version 2 write and on a change record: `INSERTED`, `UPDATED`,
  `DELETED`, `CHECKED`, `READ`, `MOVED`, `COPIED`, or `Outcome.Other` with the word of a newer
  server. A change's `replace` is `UPDATED`. `op()` is unchanged. Refs OliviaDB/oliviadb#356

### The typed layer in asynchronous code

- `AsyncV2Db`: the methods of `V2Db` under the same names as `CompletableFuture`s. A cancelled
  future sends no further request; a write in flight has an unknown outcome. Refs
  OliviaDB/oliviadb#354

### The model and the key's profile

- `EntityDb.open` refuses a class with a field that the key's profile neither reads nor writes, and a
  masked field that is not a string; an answer that does not give a declared field is a
  `DecodeException`, never an empty value; `NotFoundException` says when row rules may hide the node;
  no idempotency key is made where the profile keeps no results. `NativeClient.catalog()` and
  `NativePool.catalog()` read the data catalog over the native protocol. Refs OliviaDB/oliviadb#626
### Many inserts with the typed layer

- `V2Db.insertMany` and `insertManyAuto`: rows cut into transactions, an outcome for each row and
  each transaction, and with an idempotency key a repeat that stores every row once.
  Refs OliviaDB/oliviadb#354

### The commit point of one program

- `oliviadb-dli`: `DliProgram.outcome()` says whether that program's last commit point committed,
  for a host with several programs on one system bound to a DL/I server (C ABI 24).
  `OliviaDbSystem.outcome()` now throws rather than choose between two programs' commit points.

### Embedded database on disk

- `com.olivia-db:oliviadb-embedded`: `Embedded.openAt(directory, schema, mode, durability)` opens a database
  that stays on disk; `db.admin()` erases data subjects, backs up and releases history;
  `Embedded.restoreBackup`. Agent memory, agent state and `GET /v1/changes` answer as on a server, also in a
  temporary store. Refs OliviaDB/oliviadb#980

### Classes as the model, tokens and streams

- `oliviadb.client.url` of the Spring Boot starters takes several nodes, separated by commas or as a list, and
  `OliviaDbClient.Builder.node(URI)` adds a further node (OliviaDB/oliviadb#1164).
- A lost change stream is no longer an end of the iteration (OliviaDB/oliviadb#1167): `ChangeEvents.hasNext()` throws a
  retryable `UnavailableException` also when the answer ends cleanly, and the native `Changes` throws the same type
  instead of `UncheckedIOException`.
- A token may be given as a function: `OliviaDbClient.Builder.tokenSupplier`, and `NativePool.tls`/`tcp` and
  `NativeClient.connectTls`/`connectTcp` with a `Supplier<String>` (OliviaDB/oliviadb#1153). It is asked again shortly
  before a JWT's `exp` and after a 401; the refused request is sent once more with the new token, a write too. The Spring Boot starters
  take an `OliviaDbTokenSupplier` bean, `oliviadb.client.oauth2-registration-id` (Spring Security's OAuth2 client),
  or ask `getToken()` of the application's `OliviaDbConnectionDetails` again.
- `@DataOliviaDbTest` loads the model too: with `oliviadb.model.schema` the `EntityDb`, its transaction manager and
  the application's model repositories (OliviaDB/oliviadb#327).
- GraalVM native image: reachability metadata in the client jar and, from the annotation processor, for the model's
  classes; Spring ahead-of-time runtime hints in the starters (model classes, `db-class` package, DL/I repositories)
  (OliviaDB/oliviadb#646).
- `oliviadb-dli`: a failed library call is a `LibraryException`; a damaged store is a `StoreDamagedException` and a
  server's 403 a `ForbiddenException` with the missing `scope()` (OliviaDB/oliviadb#1053).
- Model: a value the schema's types cannot hold (an `Instant` with nanoseconds) is refused naming the field;
  `NativeClient.busyRetry` refuses a negative duration (OliviaDB/oliviadb#363, #359).
- The READMEs link the guides for the model. Refs OliviaDB/oliviadb#975.
- Model: a single insert whose key the server assigns works (it is sent as a transaction); a stored value the
  class cannot hold is a `DecodeException` naming the field; `open` over the native protocol checks the server's
  capabilities too (OliviaDB/oliviadb#626).
- `com.oliviadb.client.model`: the application's own classes as the model. `EntityDb`, repositories, listings,
  tracked `save` and `update` with receipts, transactions that depend on what they read, refusals as the
  application's exceptions, and an annotation processor for typed field constants (`Customer_`). New marks in
  `com.oliviadb.client.schema` (`@ChildCollection`, `@EntityVersion`, `@Condition`, `@Projection`, `@Code`).
- Spring Boot starter: with `oliviadb.model.schema`, an `EntityDb` bean over the application's classes and a
  `modelTransactionManager`, so `@Transactional` covers the model's writes and reads.

## [0.7.0] - 2026-12-25
`oliviadb-embedded` and `oliviadb-dli` of this release carry the 0.7.0 core: see the
[release notes](https://docs.olivia-db.com/latest/release-notes/).

- A release is published only from a tag of a commit on main, also when it is run by hand;
  the core's libraries are used only with the core release's build attestation.
### No library for musl is said so

`oliviadb-embedded` and `oliviadb-dli` on musl (Alpine) say that their jars carry no library for this C
library, which platforms they have and where to go, with the loader's error as the cause
(OliviaDB/oliviadb#943).

### A key without read no longer makes the typed client's health DOWN

Both Spring Boot starters: a 403 of the catalog is "not checked" in `oliviaDbClient`, and the schema check's
message names the missing `read` scope (OliviaDB/oliviadb#1155).
### Added (GSAM data sets of in-process DL/I)

- `oliviadb-dli`: `OliviaDbSystem.setDd`, `writeDataset` and `readDataset`. Refs OliviaDB/oliviadb#1162

### Fixed (a program ended by a call)

- `DliProgram.isEnded()` is true after a `DliAbendException` (the unit of work is backed out);
  `close()` or `abort()` still releases the program. Refs OliviaDB/oliviadb#1162

### Added (locks of in-process DL/I)

- `oliviadb-dli`: `LockWaitException.holders()` and `DliProgram.waitingFor()` say which programs keep a
  call waiting; `DliProgram.owner(Object)` gives them a name of the host's (C ABI 23). Refs
  OliviaDB/oliviadb#1078
### Spring Data read-only repositories and masked fields

- The `UnsupportedOperationException` of a read-only repository of a profile that masks a field names the field as the
  reason and the way out (`AggregateTemplate.update(path, patch)` for the other fields); it named missing grants only.

### Spring Boot starter

- The Javadoc of `AggregateTemplateRepository` injects `AggregateTemplate<?>`: the `AggregateTemplate<SdkDb>` it showed has no bean, and the application did not start. Refs OliviaDB/oliviadb#1080

### Licence files

- Every published jar, sources and javadoc jars included, carries `META-INF/LICENSE` and `META-INF/NOTICE`; the Kafka Connect plugin archive carries `NOTICE`. Refs OliviaDB/oliviadb#1081
### A batch above the request size limit is halved

- `insertMany` sends a batch the server refuses with 413 `body-too-large` again in halves, as it
  does for `txn-too-large`; only a node that is too large alone gets the error.
  Refs OliviaDB/oliviadb#1122

### A path a URL would rewrite is refused

- A raw path with `#` is refused and not sent: the part after it would be dropped and the request would name another node. Percent-encode it, as the typed calls do.

### Kafka Connect validate reports configuration errors

- The sink and source connectors report a wrong setting at `config/validate` and at `POST
  /connectors` (400), against the setting: no path, a URL that is not http(s), an unknown
  `oliviadb.source.from`, a delete field without its value, a bad field mapping. Refs OliviaDB/oliviadb#1110

### The server name applies to HTTPS too

- Spring Boot: `oliviadb.client.server-name` was used by the native connection only; HTTPS requests
  (health, the schema check, `url`-only mode) checked the host of `url`. They check the given name
  now. `OliviaDbClient.Builder.serverName` is the same option in the client. The certificate chain
  is verified as before. Refs OliviaDB/oliviadb#1111

### Less in errors, and a warning for clear text

- The client's error texts and its rate-limit warning name the route without record keys and looked
  up values.
- A connection without TLS to a host other than this machine logs one warning: the key and the data
  go unencrypted.
### Transactions: what `read` guards

- `read` in a transaction guards the node it returns, not what is under it. The documentation said
  "or anything under it", which was not so. New: `unchangedSinceAggregate` (the node and everything under it; refused
  under `rows` rules and above 100,000 nodes).
- API 2, inside a transaction: the read the commit does not check is `peek` (it was `get` before the
  release). `read` is checked. The same word no longer means opposite things in two APIs; API 1 keeps
  `get`, unchecked, as released.

### Code-first schemas

- A line break or a tab in a `label` or `description` is written as `\n` or `\t`; before, `oliviadb schema check` refused the emitted file. Refs OliviaDB/oliviadb#1096

### Redirects are errors

- An answer of 300 to 399 was returned as a success with an empty body, so a write that never reached the server looked done. It is now an error that names the status and the `Location`; nothing is followed. Refs OliviaDB/oliviadb#1096
- An `oliviadb-primary` header that is no URL threw `IllegalArgumentException` out of the retry loop; the next node is tried. Refs OliviaDB/oliviadb#1096

### Fixed (schema plan exit code)

- `oliviadb-liquibase` and `oliviadb-flyway`: a breaking schema plan of the OliviaDB 0.7 command line (exit 3) is read as a breaking plan again, so `allowBreaking` applies; before, the deploy failed with "schema plan failed (exit 3)". Refs OliviaDB/oliviadb#921

### Changed (checks)

- `OLIVIADB_REQUIRE_LIVE=1 ./check.sh`: a test skipped for want of a server, an image or a library makes the run red; `tools/allowed-skips.txt` names the skips that stay, each with its reason.

### Changed

- **Breaking for DL/I users of Spring Data:** `spring-data-oliviadb` and `spring-data-oliviadb-boot3` declare `oliviadb-dli-mapping` as an optional dependency, as the Spring Boot starters do. An application with typed aggregates alone no longer ships the DL/I engine and its native libraries. Upgrade: if you use `OliviaDbRepository`, `OliviaDbTemplate` or `@Segment` records, add `com.olivia-db:oliviadb-dli-mapping` yourself. Refs OliviaDB/oliviadb#274
- DL/I mapping: `@Field(signSeparate = true)` for `SIGN ... SEPARATE` numbers (the sign is a `+` or `-` of its own, first with `signLeading`): read and written as numbers, with checked writes. Code generated by `oliviadb` 0.7 uses it, and such a component changes from `String` to `long` or `BigDecimal`: generate the code again. Refs OliviaDB/oliviadb#965
- A request that fails on the way follows one table in all client libraries (spec `transport-errors.md`, OliviaDB/oliviadb#1009, #1014, #1015):
  one URL is retried like several; a certificate or TLS mismatch is not retryable; a write under an idempotency key is sent again;
  a missing CA file is an `UncheckedIOException`; a dropped change stream raises a retryable `UnavailableException`.
- `NativePool` tries a connect and a request again for at least 15 s and 3 rounds (`retry(Duration, int)`, `timeout(Duration)`), and waits at most 1 s between attempts.
- API 2: a write compiles only for what the profile grants (`spec/sdk-dsl.md` 3). `Txn` and `V2Db` `insert`,
  `put`, `update` and `delete` take `Keys.of(k1, .., last)` in place of the keys as varargs or a list, and ask the
  last key for `CanInsert`, `CanPut`, `CanUpdate` or `CanDelete`; `insertAuto` takes a `KeyType<K>` of an
  insertable key. Generate the code again. Refs OliviaDB/oliviadb#355
- API 2: `txnResult(key)` of `V2Db`, the stored result of the transaction sent under an idempotency key, or nothing when none has committed, without writing (needs a server of 0.7). Refs OliviaDB/oliviadb#351
- API 2: transactions that read: `Txn.peek`, `read`, `unchangedSince`, `updateChecked`, `check`, `updateAs` with `insertBound`, and `V2Db.runTxn`, which runs the function again after a 412 for a version the run read itself. Refs OliviaDB/oliviadb#351
- API 2: watching without API 1 code: the generated `watch...` methods give what `V2Db.changes` takes, with typed changes (`CanWatch.watchDecoders`, `v2.Watches`). Refs OliviaDB/oliviadb#335
- API 2: `include` reads the records a page's reference field names (generated `...Include` values; needs `oliviadb` 0.7 codegen). Refs OliviaDB/oliviadb#335
- Code-first schema emitter & Maven plugin: `SchemaEmitter` now includes inherited superclass `@Key`/`@Field` members, aligns emitted output with `oliviadb schema fmt` (`history` before `subject`, profile defaults), and passes the shared `conformance.olv` fixture; `SchemaTools` supports `--help`/`-h` and unified exit codes (`0` ok, `1` failure, `2` usage, `3` schema/plan refused); `oliviadb:schema` Maven goal logs `REFUSED` plan lines at ERROR and includes them in the failure message so `-q` shows the reason. Refs OliviaDB/oliviadb#923
- Spring: the refusal of a write by a read-only or append-only mapping no longer says only that a grant is missing: generated mappings are also read-only when reads and inserts of a `variant` differ, and `oliviadb codegen --spring` says why. Refs OliviaDB/oliviadb#925
- `check.sh`: fail on git-tracked files above 2 MiB (`tools/check_large_files.py`, with a short `ALLOW` list and unit test `tools/test_check_large_files.py`).
- `txn` waits 1 ms to min(20 * 2^(k-1), 200) ms, drawn at random, before the k-th further run after a 412 (it was 1 to 10 ms before each), so writers of one record no longer use up their runs against each other. Refs OliviaDB/oliviadb#351
- A 401 is an error of its own, `OliviaDbException.AuthenticationException`, apart from the 403 of a grant. Refs OliviaDB/oliviadb#262
- **API 2 `Masked`** prints and serialises to JSON as the text the server sent (OliviaDB/oliviadb#357).
- Documentation of listings with `where`: from the next server release `limit` is the most matches a page holds (before, the nodes examined). Paging is unchanged: follow `next` until there is none. Refs OliviaDB/oliviadb#340
- Spring: a 412 `condition-failed` of a `where` or `after` that has no single field was thrown as a plain `OptimisticLockingFailureException`, like a lost update. It is now `ConditionFailedException` (still an `OptimisticLockingFailureException`), which has `conditionName()`. Refs OliviaDB/oliviadb#326
- Idempotency keys on one-node writes: `db.idempotent(key).insert / put / update / updateWith / delete / deleteIfExists`; a write without an answer is sent again under the key, as a keyed transaction is. Over HTTP the key is a header (printable ASCII); a `JsonTransport` of your own implements `requestKeyed` for it, a `NativeTransport` the `write` with a key. Test: `KeyedWritesTest`. Refs OliviaDB/oliviadb#322
- **A stale version the caller gave no longer runs the transaction function again**: `txn` / `txnValue` (and the async forms) run it again after a 412 only when the run read the refused version itself (`t.read`, `t.updateChecked`, or `t.get` with the version given to `unchangedSince`); a version from outside the run is refused at once, so the function's side effects do not happen twice. Tests changed because they expected the second run: `TxnRetryTest.aVersionTheCallerGaveIsNotSentAgain`, `SilentDataTxnTest.theRunOfTheFunctionIsNumberedFromOne`, `TypedRequestsTest.aTransactionReturnsItsValueAndEveryOperationsPath`. `txnResult` on a server before 0.7 is `NotSupportedException`. Refs OliviaDB/oliviadb#351
- `t.read(path)` in a typed transaction: a `get` that the commit checks (`unchangedSince`);
  `Db.txnResult(key)` (and `txnResultAsync`), the stored result of an idempotency key without writing (spec
  `sdk-dsl.md` 3). Test: `TxnReadTest`. Refs OliviaDB/oliviadb#351, OliviaDB/oliviadb#322.
- Tests: the Java example of the server documentation's page on typed DL/I code from DBD, PSB and copybooks (`CodegenDocsExampleTest`, on the classes `oliviadb codegen java` wrote). Refs OliviaDB/oliviadb#878
- Code-first schemas need no field numbers: `@Field` without `number`, with `renamedFrom` and `removed` for renames and removals; `oliviadb` keeps the numbers in the schema's `.lock` file. Refs OliviaDB/oliviadb#877, OliviaDB/oliviadb#627.
- Typed reads: a field name that the server numbers differently from the generated code, under a layout the server never had, is a `SchemaMismatchException` instead of being read by number. Refs OliviaDB/oliviadb#877.
- One change stream on both transports (spec `sdk-dsl.md` 8): `watch(..).stream()` (now also on `HttpDb`) and the new `V2Db.changes(..)` give a `Db.ChangeStream` that is credit-controlled (the reader's pace is the flow control, `buffer(n)`), has `position()`, resumes by itself after `stream-paused`, a lost connection or a busy server, and ends with `PositionExpiredException` (a `GoneException`) when the history is gone. Over HTTP it is a paged pull (`poll(..)`). `NativeClient.changes(paths, from, buffer)` and the Flow publisher grant credit to a server that does it; `Changes.close()` ends a waiting `hasNext()`. The typed publishers (`watch(..).publisher()`) resume as the stream does; the raw streams of `NativeClient` and `OliviaDbClient` do not, as in the other libraries. Tests: `V2LiveTest`, `WatchTransportTest`, `ProblemTest`. Refs OliviaDB/oliviadb#333, OliviaDB/oliviadb#354
- Docs and `StatePut`: fixed `oliviadb-kafka-connect/README.md` sink `key.converter` (`JsonConverter`) and `OLIVIADB_TLS_NAME=oliviadb` notes; updated `README.md` ("What is here", embedded mode, testing link) and `docs/java.md` (repo paths under `dli/`, `generate-dbd` goal, `oliviadb-cobol4j`, removed stale open item); added `StatePut` options record (`StatePut.ttlMs`, `StatePut.expectedRevision`) and `OliviaDbClient.statePut(..., StatePut)` overload. Refs OliviaDB/oliviadb#942
- A request on a `NativeClient` or `NativePool` that is closed for good throws the new `OliviaDbException.ConnectionClosedException` (an `UnavailableException`) with `retryable()` false, so a retry loop stops; the message names `NativePool`. `NativePool` and the typed change streams go on over a new connection as before. Refs OliviaDB/oliviadb#957
- **Behaviour change**, code generated by `oliviadb codegen` 0.7.0: `model.node()` refuses (`IllegalStateException`) a model the program built or copied, such as `new Account(a.number(), a.balance(), other.path())`: the path it carries is not the one it was read with, and 0.6.5 wrote to that other record. Read the node again, or name it by its key or the parent's handle (`Customer.key(..).account(..)`). A copy that only changed another field is refused too. Regenerate the code and update the client together (`Path.requireReadAs`). Refs OliviaDB/oliviadb#557

### Fixed

- The sources jars of `oliviadb-dli` and of `oliviadb-embedded` on the GitHub release carry no native libraries, as those of `oliviadb-embedded` on Maven Central already do. Refs OliviaDB/oliviadb#544
- `oliviadb-liquibase` reports the release of the library as the database product version (it said `0.4`). The `Codecs` calls without a `Runtime` are unchanged since 0.6.7 (they mean EBCDIC and big-endian); their Javadoc now says so. Refs OliviaDB/oliviadb#966
- `oliviadb-liquibase` is built against Liquibase 4.33.0 again, the last release under the Apache License 2.0, as its description says (a dependency update had moved it to 5.0.5; the dependency is `provided`, so no jar carried Liquibase). It works with 4.33.0 and 5.0.5, and `check.sh` runs the built jar with both; the README states the advisory GHSA-gwgq-2w5j-4vrf (up to 5.0.4, fixed in 5.0.5, which is recommended) and the licence of each line.
- A lost answer to a Mem0-compatible search or listing (`POST /v3/memories/search/` and the like) is sent
  again like other reads, not reported as an unknown outcome. Refs OliviaDB/oliviadb#1011
- The pauses after a 503 `busy` (native client, transactions) are drawn from their upper half, so that callers refused together do not come back together. Refs OliviaDB/oliviadb#262
- DL/I mapping: `@Field(signLeading = true)` for `SIGN IS LEADING` without `SEPARATE`, and `@Field(nativeOrder = true)` for `COMP-5`, which is little-endian also in `Runtime.ASCII_BE` (as GnuCOBOL stores it). Without the flags an annotation reads as before, so generate the mapping code again. Refs OliviaDB/oliviadb#893, OliviaDB/oliviadb#894
- `spring-data-oliviadb`: `ChildRepository` adds `insert(parent, entity)` and `insertAll(parent, entities)` to insert new child models built in code (which have no server `path`), joining an active `aggregateTransactionManager` transaction or starting one of its own; `save` and `saveAll` on a child whose parent cannot be derived (such as a model without a `path`) now throw `IllegalArgumentException` naming `insert(parent, entity)` instead of `NullPointerException`. Docs: `docs/spring-aggregates.md` (also adds the `codegen --spring` composite-key limit and hand-written `appendOnly` example, and fixes the `@DataOliviaDbTest` image tag); `oliviadb-embedded/README.md` (adds imports, notes `/v1/state/*`, and notes that generated `<Schema>Db` accepts `JsonTransport` from 0.6.4 on). Test: `ChildRepositoryTest` (failed before with `NullPointerException`). Refs OliviaDB/oliviadb#578, OliviaDB/oliviadb#543
- `string(n chars)` fields (`spec/schema.md` 4.17): `FieldType.stringChars` (which generated code already calls), a check before a write that counts code points, not UTF-16 units or bytes, and nodes written as `string(n)` read by `string(m chars)` code (and the other way round) instead of `SchemaMismatchException`. A `string(n,ebcdic(37))` limit, which was not checked, is. Test: `CharsLimitTest`, `V2LiveTest`. Refs OliviaDB/oliviadb#647
- v2 `Codecs.TIMESTAMP` refuses a time without seconds (`2026-12-16T10:00Z`): it reads what RFC 3339 5.6 allows, like the other parsers of the client. Test: `V2DbTest.impossibleAndIncompleteTimesAreRefused`. Refs OliviaDB/oliviadb#341
- Typed-model timestamps (`Values.instant`) read RFC 3339 offsets (`+02:00`, normalised to UTC), lower-case `t`/`z` and more than six fraction digits (truncated); they were refused. Test: `TimestampTextTest`. Refs OliviaDB/oliviadb#341
- `Rows.toJson(false)` of a listing's answer is an `IllegalStateException` that says to pass `true`: it gave the last node and dropped the others, and an empty listing was reported as a protocol error. Refs OliviaDB/oliviadb#952
- The native client refuses a malformed descriptor or key as `NativeProtocolException`: a presence bit outside a byte, an offset or length above 2^31 - 1, a decimal scale outside 0..255, a `bytes(n)` or number key part that does not fit, no other exception and no allocation from such a number. Refs OliviaDB/oliviadb#967
- The native client refuses a frame longer than `max_frame` (at least 1 MiB; four times that for a CHANGE and a result's last ROWS frame) at its header and closes the connection. Refs OliviaDB/oliviadb#968
- DL/I mapping in the ASCII runtimes: zoned decimal fields are read and written as GnuCOBOL stores them (digits `X'3n'`, a negative sign `X'7n'` in the last byte); before, every `PIC 9(n)` field was refused with "invalid zone". `Codecs.decodeZoned` and `encodeZoned` take the runtime. Releases up to 0.6.5 wrote these fields with EBCDIC zones: such data still reads. Refs OliviaDB/oliviadb#878

### Licences

- The jars with a native library carry the licence texts and copyright notices of what is linked
  into that library (`META-INF/THIRD_PARTY-NATIVE.md`, `META-INF/COPYRIGHT-rust-std.html`), in
  place of the list of every component of the release. Refs OliviaDB/oliviadb#1010

### Added

- `ConflictException.expectedRevision()` and `actualRevision()`: the two revisions of a state write's version conflict as `OptionalLong` (the problem document has them as decimal strings). Refs OliviaDB/oliviadb#984
- **A node with what is under it, API 2** (`sdk-dsl.md` 3.6): `V2Db.getTree` reads the generated subtree type from one state as a `Tree` (`value`, `version`, `cuts`, `complete`); `rest` goes on with a cut listing. Refs OliviaDB/oliviadb#353
- **API 2 totals** (`sdk-dsl.md` 3.5): `count`, `sum`, `min`, `max`, `avg` and `groupBy` of a listing of the version 2 handle, with the generated field handles (`...Fields`); exact, folded page by page in one state unless the listing says `snapshot(Snapshot.ANY)`. Refs OliviaDB/oliviadb#335
- **API 2 reads give the version** (`sdk-dsl.md` 3.4): `getVersioned` of the version 2 handle returns the node and its version (`Versioned`), which `ifVersion` of a later write takes. Refs OliviaDB/oliviadb#335
- **API 2 listings** (`sdk-dsl.md` 3.2): `V2Db.list`, `V2Db.next` and `V2Db.all` of the `Listing` a generated `list...` method returns, with `from`/`to` bounds of the key, a `Cursor` bound to its listing and pinned to one state where the profile has `as_of`, `snapshot(Snapshot.REQUIRED)`. Test: `V2ListingTest`. Refs OliviaDB/oliviadb#353
- **One state or a sign** (both APIs): `snapshot(Snapshot.REQUIRED)` on a listing keeps the server's `ForbiddenException` of a profile without `as_of allowed`, for pages, `all()`, `count`, `sum`, `min`, `max` and `groupBy`; `Page.oneState()` and `walk().oneState()` say whether everything read came from one state. Without the option the behaviour is as before. `Page` has the new record component `oneState` (the three- and four-argument constructors stay). Refs OliviaDB/oliviadb#324
- Spring Data: `save` refused by a unique index throws `DuplicateIndexKeyException` itself, no longer a plain `DuplicateKeyException` that says the key exists; the Spring `ConditionFailedException` has `condition(Account.Condition.class)`. Refs OliviaDB/oliviadb#326
- Declared conditions of code generated by `oliviadb codegen` 0.7.0: `Guards.require` (both APIs), `ConditionFailedException.condition(Account.Condition.class)`; `Operand.fieldOf(path, field)` compares with a field of another node; `ConflictException.conflicts()`. Refs OliviaDB/oliviadb#321, OliviaDB/oliviadb#326
- `Written.twinId()`, `Position.before(Twin)` and `after(Twin)`; `Twin` has `equals`, `hashCode` and `toString`. Refs OliviaDB/oliviadb#352.
- `XPath.fromText(text)` of code generated by `oliviadb codegen` 0.7.0 makes the typed path from the text a refusal (`existing`) or a lookup hit gives; another type is refused. Refs OliviaDB/oliviadb#356
- `Where.compareNull`, which generated code offers as `xIsNull()` and `xIsNotNull()` on an optional field. Refs OliviaDB/oliviadb#280.
- The version 2 handle (`V2Db`) has `getMany`, `lookup`, `search` and `vectorSearch`; `NativeTransport.vectorSearch`. Test: `V2LiveTest` (scenario "reads").
- Listings have `groupBy(keys...)` and `groupSum(field, keys...)`, with the keys `Group.year`, `month` and `day`: counts and exact sums per value in one read, merged over the pages. Test: `V2LiveTest` (against a server). Refs OliviaDB/oliviadb#324
- A generated `Where` takes several comparisons of one field (`amount(GE, a).amount(LT, b)` is a range); only the same comparison twice is refused. Test: `V2LiveTest`. Refs OliviaDB/oliviadb#324
- v2 `ConditionFailedException.failed(condition)`: a 412 `condition-failed` of a version 2 write is matched to the condition of the request by value, named or not. Test: `V2LiveTest` (against a server). Refs OliviaDB/oliviadb#321
- v2 `Idempotency.key(LedgerOp.POST, ref)`: the wire key `post:ref`, the same in every SDK; and a transaction under an idempotency key whose outcome is unknown (504, no answer) is sent again under it, three times at most (also the typed `db.txn`, sync and async). Tests: `V2DbTest`, `V2LiveTest`. Refs OliviaDB/oliviadb#322
- v2 `V2Db.getAsOf(read, versionOrInstant, keys...)`, and `asOf(Instant)` on `getMany`, tree reads, listings and untyped reads (only `get` had it). Test: `V2LiveTest`. Refs OliviaDB/oliviadb#325
- v2 `V2Db.put`, `V2Db.insertAuto` (an insert at `Type/+` whose key the server assigns, given the key's `KeyType`) and `returning` on `insert`: the typed read takes its key from the answer's path (`Txn.put`, `Txn.insertAuto`). Test: `V2DbTest`. Refs OliviaDB/oliviadb#565
- `Txn.update(path, f, Guards)` returns a `Returning<M>`: `h.in(written)` is the node as `returning` showed it, as the generated model (no JSON by hand). Test: `ReturningTest`. Refs OliviaDB/oliviadb#320
- `Cmp<T>`, `Cond` and `Condition.of(name, cond)` of `com.oliviadb.client.v2`: the typed `XCond` records of `--api 2` code (`new AccountCond(Cmp.ge(BigDecimal.ZERO))`) give the `Condition` of `Guards.where` and `after`. Test: `V2DbTest.aTypedConditionIsAComparisonAndAnEmptyOneIsRefused`. Refs OliviaDB/oliviadb#565
- `V2Db` sends `Fields.toAdd()` of a generated patch as `add` (numeric fields: `addBalance`); an update may be only an add. Test: `V2DbTest.anAddIsSentAsAddAndAloneItIsEnough`. Refs OliviaDB/oliviadb#565
- `V2Db`, the database handle of `--api 2` code: `get`, `insert`, `update` (`Guards`: conditions, `ifVersion`, `returning`; with a read function the node comes back typed), `delete`, `transaction` (handles read with `Written.get`, idempotency key) and `find`, over HTTP or the native protocol. Generated keys implement `NodeKey`, drafts and patches `Fields`. Test: `V2DbTest`. Refs OliviaDB/oliviadb#565
- A test of the native codec against the specification's byte-level vectors (`conformance/native-frames.json`, a copy in the test resources with its hash pinned in `NativeVectorsTest`): varints, frames, DESCRIBE, ROWS and CHANGE. Refs OliviaDB/oliviadb#437
- Write conditions, `returning` and idempotency in the typed API (OliviaDB/oliviadb#561, #321, #322): `t.update(path, f, Guards.none().where("open", w).after(w).ifVersion(v).aggregate().returning("balance"))`, `t.delete(path, guards)`, `t.idempotencyKey("post:r1")` (the answer's `replayed()`), and `db.get(path).asOf(Instant)` (sent as an RFC 3339 time). Test: `WriteGuardsTest` (none of it existed). Refs OliviaDB/oliviadb#561
- `Written.replayed()` (a transaction sent under an idempotency key answered from the stored result; null without a key) and `Written.Result.operation()` (`Written.Op`: insert, update, delete, move, copy, unchanged, check, read, other), beside the `op` text. Test: `WrittenPathTest.eachResultHasItsOpAsAValueAndTheAnswerSaysIfItIsAReplay`. Refs OliviaDB/oliviadb#356
- A class per refusal, subclasses of the ones before (so `catch (ConflictException)` still works): under `ConflictException` `DuplicateKeyException` (reason `exists`), `UniqueViolationException` (`unique-index`), `ReferencedException`, `IdempotencyConflictException`; under `PreconditionFailedException` `ConditionFailedException`, `StaleRecordException` (`changed`), `NotYetVisibleException`; new `GoneException` (410), `TooLargeException` (413), `RateLimitedException` (429; it was the plain base class); and `path()`, `conditionName()`, `phase()` on every exception. Test: `ProblemTest.reasonAndTypePickTheRefusalClass` (failed before). Refs OliviaDB/oliviadb#326
- `ModelType.Builder.autoKey()` / `ModelType.autoKey()` (set by `oliviadb codegen` from 0.7.0 for a type whose last key part is `auto per_parent`): the new-node record has no such part and `insert` (also in a transaction) goes to `.../+`; the answer's path has the assigned value. Test: `AutoKeyInsertTest`. Refs OliviaDB/oliviadb#560

### Deprecated

- `com.oliviadb.client.v2.Retry` (the v2 retry controller): no client call uses it (a v2 call is sent once, a keyed one again under its key); it goes in 0.8. No replacement is needed.
## [0.6.13] - 2026-12-25
`oliviadb-embedded` and `oliviadb-dli` of this release carry the 0.6.13 core: see the
[release notes](https://docs.olivia-db.com/latest/release-notes/). The client code does not change.

### Security

The server and the embedded engine of 0.6.13 fix security problems; the advisories are on the
[advisories page](https://github.com/OliviaDB/oliviadb/security/advisories). The client code has no security fix.
Some requests that 0.6.12 answered are refused now; read
[Upgrading to 0.6](https://docs.olivia-db.com/latest/upgrade-0.6/) before you upgrade the server.

## [0.6.12] - 2026-12-24
`oliviadb-embedded` and `oliviadb-dli` of this release carry the 0.6.12 core: see the
[release notes](https://docs.olivia-db.com/latest/release-notes/). No change in the client code.

### Security

The server and the embedded engine of 0.6.12 fix security problems; the advisories are on the
[advisories page](https://github.com/OliviaDB/oliviadb/security/advisories). The client code has no security fix.

## [0.6.11] - 2026-12-24
`oliviadb-embedded` and `oliviadb-dli` of this release carry the 0.6.11 core: see the
[release notes](https://docs.olivia-db.com/latest/release-notes/). No change in the client code.

### Security

The server and the embedded engine of 0.6.11 fix security problems; the advisories are on the
[advisories page](https://github.com/OliviaDB/oliviadb/security/advisories). The client code has no security fix.

## [0.6.10] - 2026-12-24
`oliviadb-embedded` and `oliviadb-dli` of this release carry the 0.6.10 core: see the
[release notes](https://docs.olivia-db.com/latest/release-notes/). No change in the client code.

### Security

The server and the embedded engine of 0.6.10 fix security problems; the advisories are on the
[advisories page](https://github.com/OliviaDB/oliviadb/security/advisories). The client code has no security fix.

## [0.6.9] - 2026-12-23

`oliviadb-embedded` and `oliviadb-dli` of this release carry the 0.6.9 core: what it refuses and
does differently is in the [release notes](https://docs.olivia-db.com/latest/release-notes/) and
[upgrade notes](https://docs.olivia-db.com/latest/upgrade-0.6/). No change in the client code.

### Security

The server and the embedded engine of 0.6.9 fix security problems; the advisories are on the
[advisories page](https://github.com/OliviaDB/oliviadb/security/advisories). The client code has no security fix.

## [0.6.8] - 2026-12-23

`oliviadb-embedded` and `oliviadb-dli` of this release carry the 0.6.8 core: what it refuses and
does differently is in the [core's notes](https://github.com/OliviaDB/oliviadb/blob/v0.6.8/CHANGELOG.md) and
[upgrade notes](https://docs.olivia-db.com/latest/upgrade-0.6/).

### Fixed (high availability behind one address)

- A request that a standby, or a node that is shutting down, refused (503) is sent again on a new
  connection. Behind one address for both nodes of a pair (a Kubernetes Service, a TCP load
  balancer) it was sent on the kept connection, which stays with the node that refused, until the
  retries ran out.

### Fixed (licence files)

- The jars with a native library (`oliviadb-dli`, `oliviadb-embedded`) carry `META-INF/LICENSE`,
  `META-INF/NOTICE` and `THIRD_PARTY-NATIVE.md`, the crates linked into the libraries with their
  licences. Refs OliviaDB/oliviadb#953

### Changed

- Correction: `model.node()` is not changed in 0.6.8 (an earlier text of this entry said it was): a built or copied model that carries the path of another record still writes that record. The refusal comes in 0.7.0. Refs OliviaDB/oliviadb#557
### Upgrade note: zoned numbers written in an ASCII runtime

**Who is affected:** you use the Java mapping with `Runtime.ASCII_BE` or `Runtime.ASCII_LE` and wrote `PIC 9(n)` or
`S9(n)` DISPLAY items with 0.6.6 or earlier (the 0.6.7 entry did not say this). Those releases wrote EBCDIC zones: the
values still read, but a record whose **key** is such a number is not found, without an error, and an insert of the
same number makes a second record. Rewrite those records once (`RewriteEbcdicZonedTest`; the server documentation's
DL/I code generation page shows it). Where binary numbers have to be rewritten too, this rewrite comes first: a key
with EBCDIC zones does not match the text the binary example picks records by. Refs OliviaDB/oliviadb#891

### Fixed

- `get_many` of the agent state, the memory lists and export, `aggregates:batch-get` and vector search, sent through
  `request()`, raised `OutcomeUnknownException` when they got no answer. They read, and are sent again like a `GET`.
  Refs OliviaDB/oliviadb#969
- `Ref.keyParts()` and `v2.Ref.key()` refuse (`DecodeException`) a percent escape whose bytes are not UTF-8; before, it became U+FFFD and read as another key. Refs OliviaDB/oliviadb#572
- `NativeClient.connectTcp`, `connectTls` and `connectUnix`: a failed connect or TLS handshake is an `OliviaDbException.UnavailableException` (retryable, except a certificate that is not trusted, which names `caFile`) with the `IOException` as its cause; before, it was an `UncheckedIOException`. Code that catches `UncheckedIOException` around a connect must catch `UnavailableException`. Refs OliviaDB/oliviadb#941
- The client's module exports `com.oliviadb.client.schema` (code-first annotations in a module) and passes `org.jspecify` on, so generated code compiles with `requires com.oliviadb.client;` alone. Refs OliviaDB/oliviadb#940
- DL/I mapping and `Pcb.call` with SSA text: a character the runtime's code page cannot hold (IBM037 for `EBCDIC`, ISO-8859-1 for the ASCII runtimes) is refused, naming the field, the character and the code page. Before, it was silently replaced by the substitute byte, so text was corrupted and two different keys became one record. Data written that way cannot be restored from the database: the replaced characters are lost. Refs OliviaDB/oliviadb#938
- The server's `error` event, with which it ends a stream (a drain at SIGTERM, a credential that no longer authenticates), was handed out as a change. `ChangeEvents` and `events(...)` now throw it as an `OliviaDbException` (503 is retryable), so the Kafka source connector opens the stream again after the last position instead of failing its task on every graceful server restart. Refs OliviaDB/oliviadb#939

## [0.6.7] - 2026-12-22

### Upgrade note: binary numbers written in `Runtime.ASCII_LE`

**Who is affected:** you use the Java mapping (`oliviadb-dli-mapping` or `spring-data-oliviadb`) with
`Runtime.ASCII_LE`, and your segments have `COMP`, `COMP-4` or `BINARY` fields. Releases up to 0.6.6 wrote
those big-endian. From 0.6.7 they are read little-endian, so a value the old library wrote reads as another
number, and the bytes do not tell which order they are in. Before you upgrade your writers, rewrite the
records that Java wrote (not the ones COBOL wrote): read each field in the old order and write it in the
new one, once. The tested example is `RewriteBinaryAsciiLeTest`; the server documentation's upgrade page
shows it. Refs OliviaDB/oliviadb#891

### Fixed

- DL/I mapping (`oliviadb-dli-mapping`, `spring-data-oliviadb`) in the ASCII runtimes: zoned decimal fields are read and written as GnuCOBOL stores them (digits `X'3n'`, a negative sign `X'7n'` in the last byte). Before, every `PIC 9(n)` field was refused with "invalid zone", and numbers were written with EBCDIC zones; such data still reads. `Codecs.decodeZoned` and `encodeZoned` take the runtime. Refs OliviaDB/oliviadb#891
- DL/I mapping in `Runtime.ASCII_LE`: binary fields (`COMP`, `BINARY`, `COMP-4`) were read and written big-endian, so numbers were wrong without an error (see the upgrade note above). `Codecs.decodeBinary` and `encodeBinary` take the runtime. Refs OliviaDB/oliviadb#891
- A zoned field with its sign in the first byte is refused with a message that names `SIGN IS LEADING`. Refs OliviaDB/oliviadb#893

## [0.6.6] - 2026-12-22

No functional change. Released with the 0.6.6 server, whose `oliviadb codegen` and documentation name client version
0.6.6.

## [0.6.5] - 2026-12-22

No functional change since 0.6.4. Released so that code generated by the 0.6.5 server (`oliviadb codegen`) and the
0.6.5 documentation, which name client version 0.6.5, resolve from the registry. Refs OliviaDB/oliviadb#860

## [0.6.4] - 2026-12-21

0.6.4 is the release of 0.6.2, 0.6.3 and 0.6.4 together: their changes are listed below.

### Added

- Spring Boot 3.5 support (the last Spring Boot 3 line; Spring Boot 4.2 stays as it is): new artifacts `oliviadb-spring-boot3-starter`, `oliviadb-spring-boot3-starter-test` and `spring-data-oliviadb-boot3`, built from the sources of the Boot 4 modules (the antrun execution `boot3-sources` of `dli/pom.xml` rewrites the packages Spring Boot 4 moved: health, metrics, observation, Jackson auto-configuration, the test filters, Spring Data's `TypeInformation`) and compiled and tested against Spring Boot 3.5.16 / Spring Data Commons 3.5; same packages and class names, so moving between the lines changes the artifact ids only. Boot 3 has its own Jackson registration (Jackson 2 only), `BootVersionCheck` (refuses Boot 4 and Boot before 3.5, naming the artifact to use) and its test. The Boot 4 starter's version check now names the Boot 3 artifact. Docs: `docs/spring-boot-versions.md` (supported lines and why 3.5, what differs, upgrade note). Tests: the whole test suites of the three Boot 4 modules run on Boot 3.5 too (`./check.sh` builds both lines; the three Boot 3 modules alone: `mvn -f dli/pom.xml -pl oliviadb-spring-boot3-starter,oliviadb-spring-boot3-starter-test,spring-data-oliviadb-boot3 -am verify`), `BootVersionCheckTest` of the Boot 3 starter, `DbdCodegenTest` compiles the code of `oliviadb codegen java` against Boot 3.5. The release job deploys the three artifacts. Refs OliviaDB/oliviadb#681
- `oliviadb-dli`: `OliviaDbSystem.exportDatabase(dbd, file)`, `importDatabase(dbd, file, runtime)` and `loadHdUnload(dbd, data, runtime)` wrap `oliviadb_export`, `oliviadb_import` and `oliviadb_load_hd_unload` (JNI `Native.exportDatabase`, `importDatabase`, `loadHdUnload`; needs the JNI library of the core build that has them). `loadHdUnload` needs the Enterprise extension: without it it throws an `IllegalStateException` that names the call. Not in client mode. An import into a database emptied by deletes is refused with an error that names the deleted keys (the core fix of #670). Tests: `ReplaceRecordsTest`. Refs OliviaDB/oliviadb#670
- New module `dli/oliviadb-cobol4j` (profile `cobol4j`, built only with `-Dlibcobj.jar=...`; never published, the 4J jar is LGPL-3.0 and not on Maven Central): the class `com.oliviadb.cobol4j.CBLTDLI` (a `CobolRunnable`, found through `COB_PACKAGE_PATH`) runs the `CALL 'CBLTDLI'` statements of programs compiled with opensource COBOL 4J (v2.1.0-hotfix1) on an OliviaDB store, and `Runner` schedules the PSB and starts the program with the PCBs. Test: `Cobol4jTest` compiles a COBOL program with `cobj` and checks the statuses of GU, GN, ISRT and REPL and the stored segments (skipped without `COBJ`). Refs OliviaDB/oliviadb#673
- `oliviadb-codegen-maven-plugin`: goal `generate-dbd` runs `oliviadb codegen java` (the OliviaDB command line) on DBD and PSB sources and the copybooks of their segments, and adds the generated records (`@Segment`, `@Field`, `@Key`, `@When`, `@Child`), `OliviaDbRepository` interfaces and PSB operation classes to the compile source roots; `mappingFile` writes the mapping description. Tests: `DbdMojoTest`; `DbdCodegenTest` in `oliviadb-dli-mapping` and `spring-data-oliviadb` compile the generated text and round-trip segment bytes. Refs OliviaDB/oliviadb#678
### Fixed

- `oliviadb-client`: a connection reset or end of stream during the TLS handshake is a connection failure (`retryable=true`, no `caFile` hint); only a certificate validation failure (a `CertificateException`, `CertPathValidatorException` or `CertPathBuilderException` in the cause chain, or a handshake message naming PKIX, the certification path or the certificate) keeps the trust hint and `retryable=false`. Test: `TlsFailureTest`. Refs OliviaDB/oliviadb#685
- `oliviadb-kafka-connect` sink: a tombstone cannot be applied with a path template that reads `{value...}` (it has no value); the connector now logs a warning at start when `oliviadb.delete.on.null` is true and a template reads `{value...}`, and the record's error names the tombstone and says to build the path from `{key}`. README: tombstones need a `{key}` path, the example no longer drops tombstones silently. Test: `RecordMapperTest`. Refs OliviaDB/oliviadb#686
### Fixed

- `OliviaDbClient` with several base URLs: a `remember` under a step id that an earlier attempt sent (the first node got it and lost the answer) is `OutcomeUnknownException` when the last attempts could not be sent, not `UnavailableException`; a handshake the server ended (a reset) no longer says "its certificate is not trusted; pass caFile" (only a certificate failure does) and stays retryable. Tests: `HttpRetryTest`. Refs OliviaDB/oliviadb#659

### Security

- `oliviadb-kafka-connect` builds and tests against Kafka 3.9.2 (was 3.9.0; GHSA advisories for `kafka-clients` fixed in 3.9.1 and 3.9.2). The plugin archive does not ship Kafka's jars: the Connect worker's Kafka version is the one that runs, so upgrade the worker too.

### Changed

- `oliviadb-embedded-<version>-sources.jar` no longer carries the native libraries (12.9 MB; the `native/` resources are excluded from the sources jar, the main jar is unchanged). Checked by building the jar over a directory with `.so` and `.dylib` files. Refs OliviaDB/oliviadb#544
- Java `watch(..).from(position)` (`HttpDb` and `NativeDb`) and `Change.position`: the Javadoc says a position is exclusive, the stream starts after the change at that position (core spec native-protocol.md 4); a test against a live next-062 server fixes it (`LiveServerTest.fromAPositionStartsAfterTheChangeAtThatPosition`). Refs OliviaDB/oliviadb#577
- `NativeClient.txn` Javadoc: the answer of an applied transaction; a refusal is thrown as `OliviaDbException`, not returned (it said it returned the route's status and answer). Refs OliviaDB/oliviadb#577
- `oliviadb-testcontainers`: the keys of `OliviaDbServer` and `OliviaDbContainer.withKey` are written with the 0.6 member `scopes` and default to `read`, `write` (they were `profiles: ["read", "memory"]`, the deprecated names); `OliviaDbServer.builder().scopes(..)` is new. `readyTimeout(Duration)` (default 20 s, was fixed) sets how long `start()` waits for the ports. The ephemeral server and container now say they need OliviaDB 0.6.0. Refs OliviaDB/oliviadb#571
## [0.6.1] - 2026-12-20

### Changed

- The repository is REUSE 3.3 compliant (`REUSE.toml`, `LICENSES/`, a `reuse lint` step in `check.sh` and CI) and has a REUSE badge.

- **Breaking since 0.6.0, now stated:** `AggregateTemplate` throws Spring's `DataAccessException`s outside a transaction as it does at a commit (0.5.x threw the client's `OliviaDbException` subtypes there), so a `catch (OliviaDbException e)` around a template call no longer runs: use the Spring exception (409 `DuplicateKeyException`, 404 `DataRetrievalFailureException` or `find`, 412 `OptimisticLockingFailureException`, 400/413/422 `InvalidDataAccessApiUsageException`, 429/503 `TransientDataAccessResourceException`, 504 `OutcomeUnknownDataAccessException`); the `OliviaDbException` is the cause (`getCause()`). The table is in `docs/spring-aggregates.md` ("Exceptions"). Refs OliviaDB/oliviadb#558

### Added

- `OliviaDbClient.stateClear(namespace)` (OliviaDB/oliviadb#538): deletes exactly one namespace (not the ones below it) in one request and all or nothing on a 0.6.2 server (`state_delete` with `all`), as `state_clear` of the Python client; a server that answers 422 `unknown argument` gets the per-document delete. Test: `StateClearTest`.
- `OliviaDbClient.recall(query, budget, thread, threadOnly)`: the typed form of the `thread` and `thread_only` arguments of `/v1/memory/recall` (with `threadOnly` only the episodes of the thread are in the pack; facts and digests carry no thread and are left out). `threadOnly` without a thread throws `IllegalArgumentException` before any request, as the server refuses it. `recall(Map)` took it before. Refs OliviaDB/oliviadb#544

- `adapters-latest` workflow: a nightly run of the LangChain4j and Spring AI adapters' tests on the newest released framework versions (reports only); the LangChain4j embeddings test dependency version is a property.

- `oliviadb-kafka-connect` builds a Kafka Connect plugin archive (`oliviadb-kafka-connect-<version>-plugin.zip`: the connector jar, `oliviadb-client` and its dependencies, none of Kafka's own jars; the same bytes on every build), `PluginArchiveTest` checks its contents, and the release attaches it to the GitHub Release. Refs OliviaDB/oliviadb#534

### Fixed

- `OliviaDbClient`: a `remember` with a `stepId` that was sent and got no answer (one node, or the retries ran out) is `OutcomeUnknownException`, not `UnavailableException` ("a read, nothing was applied"): the step may have committed. A read stays `UnavailableException`; a request that never left too. The native clients already raised `OutcomeUnknownException` for a transaction under an idempotency key, and the HTTP client does not send one again, so they were not affected. Refs OliviaDB/oliviadb#659
- The test server helper `tools/spawn-server.py` wrote `instance.json` in place, so a test that read it under load could see half of it; it is now written to a temporary file and renamed (a test in `tools/test_spawn_server.py` stops the writer half way and looks at the file).
- `@DataOliviaDbTest` starts in an application that has `spring-boot-starter-actuator`: the starter's `oliviaDbReadiness` bean needed the actuator's `HealthEndpointProperties`, which the slice does not load, and failed the context. It reads the properties through an `ObjectProvider` now (without them the readiness group is extended as with no setting). The `@Configuration` classes of the application (a hand-written `AggregateMapping`) and `@Repository` classes stay out of the slice as in the Boot slices; the page says to `@Import` them. Refs OliviaDB/oliviadb#573
- `oliviadb-embedded`: `EmbeddedClient` threw the base `OliviaDbException` for every refusal; it now throws what the HTTP client throws for the same status (`NotFoundException` 404, `ConflictException` 409, `PreconditionFailedException` 412, `ForbiddenException` 403, `InvalidRequestException` 400 and 422), through `OliviaDbException.of`, as the embedded page of the documentation says. Code that catches `ConflictException` (an idempotent insert on 409) or `PreconditionFailedException` (a retry on 412) behaves the same against a server and in an embedded test. Refs OliviaDB/oliviadb#621
- `Ref.keyParts()` and `v2.Ref.key()`: a reference text with a bad percent escape is the client's `DecodeException` (an `OliviaDbException`), not `URLDecoder`'s `IllegalArgumentException`. The 0.6.0 notes named the same method twice (`Ref.keyParts()` for `dsl.Ref`, `Ref.key()` for both `Ref` classes): `dsl.Ref` has `keyParts()` and never had `key()` (0.5.5 either), `v2.Ref` has `key()`, so the upgrade step "rename `ref.key()`" applies to `v2.Ref` users only; the entries now say so. A reference text holds key parts only (`C1/N%2F2`, network-api.md "References"), no type names: `new Ref<>("Merchant/M1")` is a path, not a reference, and `Ref.to(path)` makes the text from one. Refs OliviaDB/oliviadb#572
- `oliviadb-embedded`: a store that is not closed (a test that failed before its cleanup, a forgotten `close()`) is closed by a shutdown hook when the JVM ends, so its directory (8 MB or more) does not stay in `java.io.tmpdir`. The extracted library's directory is registered for deletion in the right order (the directory first, so that the file goes before it and the directory is empty: `deleteOnExit` runs in reverse) and has its own prefix, `oliviadb-embedded-lib-`, so it is not taken for a store's. The library's own store directory (`oliviadb-embedded-<pid>-<n>`) is made by the core's C library; a process that is killed (`kill -9`, a CI timeout) cannot clean up after itself, so `open` also removes the store directories of processes that no longer run once they have not been written for ten minutes (the age keeps a store of a process in another PID namespace, in a container that shares the temporary directory, that is in use). The C library itself (a store made through the C ABI) is unchanged: a core change is needed for it to remove its directory on its own. Refs OliviaDB/oliviadb#622
- `oliviadb-embedded`: a request the in-process engine has no route for (the change stream `/v1/changes`, agent memory `/v1/memory/*`) is a `404` whose detail says the feature is not available in embedded mode and to use a server (an ephemeral `oliviadb-server` or the container); it was the engine's bare `no native route GET /v1/changes`, which looked like a missing node (the engine's text is kept at the end). A node that does not exist keeps its own 404. Still open here: the generated `<Schema>Db` has constructors for `OliviaDbClient` and `NativeTransport` only, so `new ShopDb(embeddedClient)` does not compile; the constructor taking a `JsonTransport` is emitted by the core's code generator (`oliviadb-schema` `codegen/dsl_java.rs`), not by this repository. Use `new Db(client)` meanwhile. Refs OliviaDB/oliviadb#623
- Spring starter, `AggregateTemplate`: the client's own refusal of a value (422 from a field's limit, raised before any request) is the same `InvalidDataAccessApiUsageException` inside a `@Transactional` method as outside one (inside it was the raw `OliviaDbException`); `getAll` and `updateAs` translate their refusals too. Refs OliviaDB/oliviadb#558
- Spring Data: the generated `<Schema>Repositories` is no longer registered when the context already holds a bean of the name of one of its `@Bean` methods (an application class `CustomerMapping` is the bean `customerMapping`): 0.6.0 failed to start with a `BeanDefinitionOverrideException`; now a warning names the beans and the application's own stand. Refs OliviaDB/oliviadb#559
- Spring AI `OliviaDbSessionRepository`: an append that fails after the event version was reserved (a 413 for an event over 1 MiB, a dropped connection) undoes what it wrote and gives the range back, so `appendEvents` is all or nothing and can be retried; a retried `appendEvent` stores the event instead of returning success for an id claimed by the failed call (a claim that names no stored event is taken over). Refs OliviaDB/oliviadb#541

- `oliviadb-kafka-connect` is published on Maven Central (`com.olivia-db:oliviadb-kafka-connect`): the module was outside the root pom's `<modules>`, so no CI run built it and no release deployed it, though the README and CHANGELOG named it. It is now a module of the build and of the release, `tools/check_deployed_modules.py` fails on a pom with a `release` profile that the build does not reach, and `release.yml` has a dispatch that deploys one module of a release that is out (how 0.6.0 of the connector gets to Maven Central).

## [0.6.0] - 2026-12-18

### Added

- `oliviadb-embedded` is deployed to Maven Central by the release workflow, with the core's JNI
  libraries. Refs OliviaDB/oliviadb#212

- `Ref.keyParts()`: the decoded key parts (`Ref.key()` before; the name `key()` is the typed key in Rust, TypeScript and Python). A reference's typed key in Java stays `Merchant.of(ref)`: the path class cannot be derived from `Ref<T>`. Upgrade: rename `ref.key()` to `ref.keyParts()`. Refs OliviaDB/oliviadb#344
- `v2.Ref.key()`: the target's key parts decoded, in order across the levels, to compare with the target's own key (the `dsl.Ref` method is `keyParts()`, above). No reference is `null` now: the Jackson modules (Jackson 2 and 3) read a JSON null into a `Ref` as `null`, not `new Ref<>("")`, and write a `Ref` of empty text as null; an empty text is still read. `Ref.isNone()` is deprecated: test for `null` (an optional field) instead; a required reference is never `""` (the server refuses it). Upgrade: replace `ref.isNone()` by `ref == null`. Refs OliviaDB/oliviadb#344
- `OliviaDbClient.statePut` sends `expected_revision` (the map form renames the deprecated `expected_version`; both is an error) and reads `revision` from the answer. Refs OliviaDB/oliviadb#257
- `com.oliviadb.client.v2.Find` (with `Find.Hit` and `Find.Answer`): the runtime of the typed `find` that generated v2 code (`oliviadb codegen --api 2`) builds for each index a profile may use; reads the answer of `GET /v1/find/{type}` into the generated model. Refs OliviaDB/oliviadb#114
- `NativeClient.find(type, by, key, params)`: ask a node type by the value of its fields (native route `FIND`, `GET /v1/find/{type}`); the server chooses the index. Refs OliviaDB/oliviadb#114.
- `NativeClient.findAsync`, `NativePool.find`/`findAsync`, `NativeTransport.find`/`findAsync` and `OliviaDbClient.find`/`findAsync` (`GET /v1/find/{type}` over HTTP): the same question on the async native calls, the pool and the HTTP client; FIND is a read, so a busy server or a lost connection sends it again. Refs OliviaDB/oliviadb#114.

### Deprecated

- `spring-data-oliviadb`: `AggregateRepository.findAllAfter` (the SDK's own `Page` beside Spring Data's) is deprecated for `findAll(ScrollPosition, Limit)`, which returns a `Window`; it is removed no earlier than 0.7. Upgrade: `repo.findAll(ScrollPosition.keyset(), Limit.of(n))`, then `window.positionAt(window.size() - 1)` for the next one. Refs OliviaDB/oliviadb#359
### Fixed

- `OliviaDbClient.changeStream` and `events` send one `Accept: text/event-stream` header instead of that and `application/json`: against a real server the stream was answered as a JSON batch and ended at once. Refs OliviaDB/oliviadb#179.
- `Written.path()` of a write of one operation (a `put`) is the path of its result instead of null. `OliviaDbContainer` exposes the HTTP and native ports it binds (no `Target port ... is not exposed` warning from the wait strategy on every start); `withFreshTenantConnection(principal)` makes the `@ServiceConnection` connection a fresh tenant (`connectionTenant()`, the bearer token instead of the default key). Refs OliviaDB/oliviadb#275.
- `NativePool`: a refusal the server marked retryable is sent again even when the client has not yet seen the connection end (a rare race that threw the refusal). Refs OliviaDB/oliviadb#262.

- `NativeClient` reads (`get`, `lookup`, `search`, `count`, `batchGet`) are sent again for up to 10 s while the server answers 503 busy (not carried out), with a pause of 50 ms growing to 1 s; `NativeClient.busyRetry(Duration)` changes the time (`null` or zero: not at all). Refs OliviaDB/oliviadb#262
- `Db.txn`, `txnValue` and `txnValueAsync` do not send again a request they just had refused: a function that builds the same operations (a version the caller gave `unchangedSince`) fails with the 412 after one request, not four. They also send a transaction again for up to 10 s while the server answers 503 busy (not carried out), on the native transport as the HTTP client does. Refs OliviaDB/oliviadb#262

### Added

- `oliviadb-kafka-connect`: `OliviaDbSourceConnector`, a Kafka Connect source over the change stream (`GET /v1/changes`): one record per change (key the node path, value the change, offset the stream position), resumes after the last committed position, opens the stream again when it drops; tests with a scripted stream and a real Kafka broker against a real server. Refs OliviaDB/oliviadb#179.
- Maven plugin: `oliviadb:schema` on a project that was not compiled fails with a message that names the class and says to run `mvn compile oliviadb:schema`, instead of a bare `ClassNotFoundException`; a test pins that a Java enum without a `type` is emitted with its constant names as stored texts. Refs OliviaDB/oliviadb#290
- `Cursor`, `Page.cursor()`, `ListReq.after(Cursor)`, `ListReq.from(parts)` and `ListReq.descending()` (`order=desc`): one continuation value, an inclusive start key and reverse key order for a listing; `ListReq.where` refuses a filter of another type with an `IllegalArgumentException`. Refs OliviaDB/oliviadb#353, Refs OliviaDB/oliviadb#359
- `spring-data-oliviadb`: `count()` and the total of `findAll(Pageable)` are the server's count of the listing, and the window stops reading when it is full, instead of decoding every root. Refs OliviaDB/oliviadb#359
- `OliviaDbException.opIndex()` and `reason()`: the place of the refused operation in a transaction and the server's stable word for why (`exists`, `unique-index`, `referenced`, `changed`, ...). `InsertedMany.Item` has a fourth component `cause` (the three-argument constructor stays) and `InsertedMany.causes()` lists the nodes the server named as the cause of a failed chunk, from `op_index`. Refs OliviaDB/oliviadb#326, Refs OliviaDB/oliviadb#330, Refs OliviaDB/oliviadb#359
- `spring-data-oliviadb`: `findAllById` reads the roots with `batchGet`, one request per 100 ids in one snapshot, instead of one request per id (an entity with a version component is still read id by id); `AggregateTemplate.getAll`. Refs OliviaDB/oliviadb#359
- Spring AI `OliviaDbSessionRepository`: the 2.1 `SessionRepository` (sessions, an ordered event log with idempotent appends, `appendEvents` with an expected version, `findByMetadata`, expiry) on agent state, passing `AbstractSessionRepositoryContractTests` (56 tests); needs a server that reads a value with its own version. Refs OliviaDB/oliviadb#411.
- Spring AI `OliviaDbVectorStore`: `upsert(List<EmbeddedDocument>)` (replaces by id, text, metadata and the caller's vector; a batch with mixed vector lengths, or a length other than the `EmbeddingModel`'s, is refused before anything is written) and `similaritySearch(float[], SearchRequest)` (ranked by the query embedding; the query length is checked against the `EmbeddingModel`'s). Refs OliviaDB/oliviadb#411.
- Spring AI `OliviaDbChatMemoryRepository`: metadata of user, assistant and system messages and the media of user and assistant messages (URI, text or bytes) are stored and read back (before, only type and text); `saveAll` removes the generations of parallel or failed saves that are older than `orphanGrace(Duration)` (default 5 minutes) instead of leaving them until `deleteByConversationId`. Refs OliviaDB/oliviadb#409, OliviaDB/oliviadb#410.
- Spring AI `OliviaDbChatMemoryRepository.saveAll`: a save that fails part way (a message refused with 413, a network error) removes the generation it began, so a failed save leaves nothing behind (before: until a later save swept it or `deleteByConversationId`). Refs OliviaDB/oliviadb#410
- LangChain4j `OliviaDbChatMemoryStore`: a null or blank memory id is refused with an `IllegalArgumentException`; the memory id is keyed as text (ids 42 and "42" are one chat), now documented. Refs OliviaDB/oliviadb#413.
- Spring Data: `ChildRepository<M, ID, P>` and `AggregateMapping.child` (+ `withDelete`): a repository for a child type, read by a composite id, listed under its parent (`findAllByParent`: list, stream, `Window`), `save` inserts, writes the profile does not grant are refused by name; tested on a live server with `Shelf/Book`. The newest N children (descending listing, #324), derived queries on a child repository and generated child mappings are open. Refs OliviaDB/oliviadb#327
- Spring Data: `@DataOliviaDbTest` (`com.oliviadb.data.test`), a slice test of the repositories and the template: the aggregate client's auto-configuration and the generated mappings, the application's other `@Component`s left out, no rollback by itself (documented). Refs OliviaDB/oliviadb#327
- Spring Data: `save` and `delete` of an entity with a `@Version` send the version guard with `scope: "aggregate"` (`AggregateTemplate.unchangedSinceAggregate`, `Txn.unchangedSinceAggregate`), so a child changed since the read refuses the write of the root with `OptimisticLockingFailureException`. Refs OliviaDB/oliviadb#250
- Spring Data: the generated `<Schema>Repositories` next to `oliviadb.client.db-class` registers without an `@Import` (`oliviadb.client.aggregate-mappings=off` turns it off), and `findById(id, Fetch)` reads a root with its subtree in one trip (`Fetch.tree()`, `Fetch.tree(n)`; `AggregateMapping.withTree`). Refs OliviaDB/oliviadb#327, OliviaDB/oliviadb#260
- `oliviadb-testcontainers`: `OliviaDbServer`, an `oliviadb-server` process in its ephemeral mode with the connection side of `OliviaDbContainer` (`http()`, `connect()`, `caFile()`, `key()`), a port range (`ports(from, to)`) and a name (`name(..)`) and a principal (`principal(..)`), no Docker; `close()` stops it and removes its directory. Refs OliviaDB/oliviadb#119
- `AggregateMapping.readOnly` and `AggregateMapping.appendOnly`: a repository for a profile that grants only `get` and `list`, or also `insert`; the writes it lacks throw `UnsupportedOperationException` naming the grant, and `codegen --spring` writes them. Refs OliviaDB/oliviadb#253, OliviaDB/oliviadb#327
- `AggregateTemplate.check` and `AggregateTemplate.updateAs` (a `Bound` result; outside a transaction it is a transaction of its own); `Bound.value()` before the commit says that it is read after the outermost transaction commits. Refs OliviaDB/oliviadb#251
- The starter's template-based base class is `AggregateTemplateRepository`; `com.oliviadb.spring.client.AggregateRepository` stays as a deprecated subclass (removed in 0.7), so it is not mistaken for the Spring Data `AggregateRepository`. Refs OliviaDB/oliviadb#260
- Docs: spring-aggregates.md tabulates the repository models and their enable annotations and has the upgrade steps from 0.5 (class rename, no `@Import`, primary transaction manager). Refs OliviaDB/oliviadb#260

### Changed

- With the DL/I and the aggregate transaction manager in one context, `aggregateTransactionManager` is the primary one (an unqualified `@Transactional` reaches the typed client); `oliviadb.client.primary-transaction-manager=dli` keeps the 0.5 choice. Refs OliviaDB/oliviadb#260

- `oliviadb-kafka-connect` (new module): a Kafka Connect sink connector that writes records into aggregates: path template and field mapping from the configuration, whole-node `PUT` (idempotent on replay), delete on tombstone or marker field, retries, errant-record reporting; tests with a real Kafka broker (Testcontainers) and the in-memory documented routes. No idempotency key on aggregate writes exists in the server yet; the README says what replay does. Refs OliviaDB/oliviadb#179
- `oliviadb-embedded` (new module): the aggregate engine in the JVM, for tests and tools (`Embedded.open(schema)`, `freshTenant(principal)`, `EmbeddedClient.loadNdjson`); `new Db(client)` runs generated typed code unchanged over it. The jar carries `liboliviadb_embedded_jni` per platform, as `oliviadb-dli` carries its library. `com.oliviadb.client.JsonTransport` is the interface an in-process client implements (`OliviaDbClient` does), `Db(JsonTransport)` its constructor. CI sets `OLIVIADB_EMBEDDED_LIB` and `OLIVIADB_REQUIRE_EMBEDDED=1`, so the tests run there and do not skip. Refs OliviaDB/oliviadb#212
- `oliviadb-flyway` (new module): Flyway Java migrations `DeploySchemaMigration` (plan first, breaking changes refused, baseline kept in agent state) and `BackfillMigration` (guarded, resumable); `CliSchemaDeployer` logs through `System.Logger` so it runs without Liquibase on the class path. Refs OliviaDB/oliviadb#178
- Code-first: `@Field(optional = true)` and a `java.util.Optional<T>`, `OptionalInt`, `OptionalLong` or `OptionalDouble` component declare an `optional` field (`T` gives the inferred type); a key part cannot be optional. Refs OliviaDB/oliviadb#272
- `oliviadb-dli` tests: the IMS operational scenarios (load with lookups, walk, delete of a key range and insert into the gap, at two sizes) through the Java API, with the times printed. Refs OliviaDB/oliviadb#370
- The typed `Db.ChangeStream` of `NativeDb.watch(..).stream()` has `startPosition()` and `startConfirmed()`: where the server fixed the start before the call returned; empty against a server older than 0.6. Refs OliviaDB/oliviadb#379
- Change streams wait for the server's acknowledgement: HELLO offers `change_started=1`; `NativeClient.changes` returns after `STARTED` with `startPosition()` / `startConfirmed()`, and `OliviaDbClient.changeStream` does the same for the event stream's `started` event (it waits `STARTED_WAIT`, 3 s, for a server that sends none). A write made after the call returns is on the stream; against a server without the acknowledgement the start is unconfirmed and the behaviour is as before. Refs OliviaDB/oliviadb#379
- `com.oliviadb.client.v2`, the 0.6 typed facade beside the frozen v1 surface: `Version` (a final class with private bits, canonical text, unsigned order, Jackson integers read exactly), `Decimals` (`BigDecimal`, up to 63 digits, `eq` and `hashKey` by value, `rescale` with an explicit mode), `KeyText` (RFC 3986 encoding, `~` encoded), `Retry` (the controller: one send by default, writes with an unknown outcome never sent again), `Reported`, `Masked`, `Change`, `Ref` and the `Codecs` of generated types. Refs OliviaDB/oliviadb#344, OliviaDB/oliviadb#349

### Fixed

- Spring Data: the cursor parameter of `AggregateRepository.findAllAfter` is `@Nullable` (the Javadoc says to pass null for the first page, and Spring Data refused it). Refs OliviaDB/oliviadb#275

- Java client: a request body over 64 KiB is sent over HTTP/1.1 with `Expect: 100-continue`; over HTTP/2 the server sends no `100`, and the JDK waited for it (5 s alone, the whole request timeout under load, which read as "outcome unknown" for a large LangChain4j chat). Refs OliviaDB/oliviadb#268
- `oliviadb-langchain4j`: the chat store keeps one document per message (see the entry below) and reads a chat stored as one document, as a string or as a JSON array. The async store methods LangChain4j 1.24 calls for `CompletableFuture` AI Service methods are implemented. `OliviaDbEmbeddingStore.removeAll` with no ids does nothing, and `remove` of a null or blank id is an `IllegalArgumentException`, as `EmbeddingStoreWithRemovalIT` requires. Refs OliviaDB/oliviadb#268, Refs OliviaDB/oliviadb#412, Refs OliviaDB/oliviadb#413
- `oliviadb-spring-ai`: `OliviaDbChatMemoryRepository` refuses a null or blank conversation id (a null id deleted every conversation under the root) and does not store tool responses and tool-calling assistant messages, which could not be read back. Refs OliviaDB/oliviadb#407, Refs OliviaDB/oliviadb#408
- Java client: an untrusted server certificate is an `UnavailableException` that says the request did not reach the server and is not retryable. Refs OliviaDB/oliviadb#400
- Spring Data: `findById` of a root, a child or a read-only/append-only mapping answers empty for a missing node again (the template raises `DataRetrievalFailureException` since #249, which the repositories read as an `OliviaDbException`; Refs OliviaDB/oliviadb#249, Refs OliviaDB/oliviadb#327)
- `oliviadb-client`: `insertMany` (and the fixture loader) sends a chunk that the server refuses with 413 `txn-too-large` (above `txn scope ... max N records`, nothing applied) again in halves, down to one node, as the Rust client does; the chunk was failed whole before. Refs OliviaDB/oliviadb#269

- LangChain4j `OliviaDbChatMemoryStore` stores one document per message (it stored the whole chat as one document and failed with 413 above 1 MiB); a chat stored by earlier versions is still read. Refs OliviaDB/oliviadb#268
- `updateChecked` refuses a field the profile's update grant does not list, before anything is sent, for code generated for 0.6 (`ModelType.Builder.granted`); older code leaves it to the server's 403. Refs OliviaDB/oliviadb#339
- `Path.requireKey`: a generated model's `node()` refuses a path of its type with another key than the model's own, so a model read from a request body cannot redirect a write. Refs OliviaDB/oliviadb#343

## [0.5.5] - 2026-12-16

### Changed

- Spring starter, `AggregateTemplate`: reads and writes outside a transaction raise Spring's `DataAccessException`s (`DataRetrievalFailureException` for a 404, `find` empty) instead of the client's `OliviaDbException`; inside a transaction a read of a node or collection that overlaps one the transaction has written throws `IllegalStateException` instead of answering "not found" (the transaction is sent at its commit); the message of an `OutcomeUnknownDataAccessException` raised at a commit no longer starts with "the transaction was not committed". Refs OliviaDB/oliviadb#249.
- **Breaking for DL/I users of the Spring Boot starter:** `oliviadb-dli-mapping` (and through it `oliviadb-dli` with its native libraries) is an optional dependency of `oliviadb-spring-boot-starter`. An application that uses the aggregate client alone no longer ships the DL/I engine; one that uses `oliviadb.data-dir`, `DliTemplate` or the DL/I repositories adds `oliviadb-dli-mapping` itself. The DL/I auto-configuration is skipped when `com.oliviadb.dli.OliviaDbSystem` is not on the class path. Refs OliviaDB/oliviadb#274.
- `oliviadb-spring-boot-starter-test` and `spring-data-oliviadb` depend on `oliviadb-dli-mapping` themselves, now that the starter does not bring it. Refs OliviaDB/oliviadb#274.

- The published poms name the issue tracker (`<issueManagement>`); the READMEs of `oliviadb-client` and `oliviadb-dli` link this changelog and the core's release notes. Refs OliviaDB/oliviadb#366
### Added

- `oliviadb-dli`: `OliviaDbSystem.replaceRecords`, `checkRecords` and `exportRecords` (record `SegmentRecord`) set a whole database to a given content in one call, validated first and swapped atomically, and read the segments back in hierarchic sequence (C ABI 20, `oliviadb_replace_records` and `oliviadb_export_records`; needs the JNI library of OliviaDB 0.5.5). Not in client mode.

### Fixed

- Spring starter: a 409 from a unique index is a `DuplicateIndexKeyException` (a `DuplicateKeyException`) with `index()` and `existingPath()`; a 504 and a connection lost after the request was sent are an `OutcomeUnknownDataAccessException` (not transient, not a `DataAccessResourceFailureException`: the write may have been applied). Refs OliviaDB/oliviadb#249
- Spring starter: the `Db` bean is declared as the class of `oliviadb.client.db-class`, so a generated `BankNativeDb` can be injected; the docs say how to avoid a clash of the generated bean names with the application's. Refs OliviaDB/oliviadb#317
- The HTTP client waits the exact `retry-after-ms` a 429 carries (the `Retry-After` is whole seconds, at least 1) and logs the first 429 at WARNING. Refs OliviaDB/oliviadb#319
- A native change stream decodes the erased CHANGE frame of a server older than 0.5.4 (it ends at `parent`, with no node and no identity) as an erasure with an empty path and type, so a mixed deployment does not fail at it; the typed `Change` has an `erased` member (`before` and `after` are null for it). The 0.5.4 entry for #308 below needs server 0.5.4 for the node identity. Refs OliviaDB/oliviadb#308
- The refusal of a watch on a `%2A` level names `oliviadb codegen` 0.5.4 or later for `.any()` below the root. Refs OliviaDB/oliviadb#311
- Code generated for a newer schema version reads an optional field that a server on the older version does not have as `null`, not as `""` (or 0, or the first enum member): a node written by a layout without the field gets `null` for each optional field of the model, not the type's default. Required fields keep the default (`spec/schema.md` 4.5). Refs OliviaDB/oliviadb#316
- A transaction that committed but whose answer left the per-operation results out (`results_omitted`) no longer throws `IllegalStateException` from `txn`/`txnValue` after the commit, which a generic retry answered by writing again: it returns, and `Bound.value()` throws `OliviaDbException.OutcomeUnknownException` (committed, `retryable()` false, `version()` set). Refs OliviaDB/oliviadb#348
- `txnAsync` and `txnValueAsync` run the transaction function on a daemon thread pool of the library instead of `ForkJoinPool.commonPool()`, and take an `Executor` (`txnValueAsync(f, retries, executor)`, `txnAsync(f, executor)`): a read inside the function blocks its thread. Refs OliviaDB/oliviadb#347
- `Txn.attempt()` gives the number of the run of a transaction function, and the docs say that the function may run again after a failed precondition (keep side effects out of it) and that `Txn.get` is not part of the transaction. Refs OliviaDB/oliviadb#351
- A typed read, update or delete refuses a path that does not name its node's type (`IllegalArgumentException`), and a write refuses a twin addressed by position (`Twin.at(n)`, `@n`): it names whichever child is n-th when the write arrives, so two concurrent "delete the first note" deleted two notes; give `Twin.ord`. Refs OliviaDB/oliviadb#343, OliviaDB/oliviadb#352

## [0.5.4] - 2026-12-16

Not published as a whole: the core release, the engine crates, Maven Central and PyPI were not built (the macOS release runners were unavailable). Everything listed here ships in 0.5.5.

### Fixed

- `Txn.updateChecked` clears an optional field its function sets to `null` (it was left out of the diff and nothing changed), refuses a required field set to `null`, and throws `IllegalArgumentException` for a change to a key, a path, a child listing or a field the profile does not write instead of dropping it; a generated patch's `setX(null)` throws `NullPointerException` at the call (use the clear method) and a patch that sets and adds nothing is refused before it is sent. Refs OliviaDB/oliviadb#338, OliviaDB/oliviadb#339
- A filtered listing's page can be empty and still have a `next`: `all()` and `pages()` are tested to follow it, and `limit` is documented as the nodes examined with `where` (a page size for `count`/`sum`/`min`/`max`). The `Page` redesign (items returned, opaque cursor) follows in 0.6.0. Refs OliviaDB/oliviadb#340
- A timestamp such as `2026-01-01T24:61:99Z` is not a value (it was added up to the next day); impossible dates were already refused by `java.time`, and tests pin both. Refs OliviaDB/oliviadb#341
- A required field given as `null` in a new node or a model written back is refused with `IllegalArgumentException` naming it instead of being left out of the body. Refs OliviaDB/oliviadb#350
- Typed paths name a wildcard below the root with a pattern (`Customer.any().accounts().any().postings()`, generated records `CustomerPattern` and `CustomerPatternColl`; `AccountColl.any()` under a concrete parent): `Customer.any()` is a `CustomerPattern`, which implements `CanWatch` only, so `delete`, `update` and `get` of it do not compile; a watch of the key `"*"` encoded as a literal (`%2A`) throws `IllegalArgumentException` instead of delivering nothing. Needs code generated by the matching `oliviadb codegen`. Refs OliviaDB/oliviadb#311, OliviaDB/oliviadb#345
- The change buffer of a native watch (`publisher(capacity)`, default 256 frames, `503 change buffer full` when a subscriber falls behind and the stream is cancelled) is documented with its limit and policy in the client's README. Refs OliviaDB/oliviadb#310
- `OliviaDbContainer` takes its host ports and a Docker container name: `withPorts(http, native)`,
  `withPortRange(from, to)` and `withName(name)` (the ports were always random in 20000-29999 and the container had no
  name). Refs OliviaDB/oliviadb#119
- `@Transactional` on a Spring method that returns a `Mono`, `Flux` or another reactive type is refused at the call
  with `IllegalTransactionStateException` ("AggregateTransactionManager is not reactive") instead of committing an empty
  transaction around the assembly of the pipeline and running the writes outside any transaction. Refs OliviaDB/oliviadb#307
- `NativePool`, the starter's default transport, reads counts (`count()` of a Spring Data repository, `sum`): it
  delegates to a pooled `NativeClient` instead of throwing `UnsupportedOperationException`. Refs OliviaDB/oliviadb#317
- Spring Data `save` of a new aggregate inserts the children the model holds with the root (`AggregateMapping.withChildren`,
  written by `codegen --spring` for every child type the profile may insert), and refuses with
  `InvalidDataAccessApiUsageException` an entity that holds children no insert covers, instead of writing the root
  alone. Needs code generated by the matching `oliviadb codegen`. Refs OliviaDB/oliviadb#250
- `db.lookup(Many)` on an index that is not unique returns every hit, over HTTP and the native protocol, blocking and `sendAsync()`: it follows the server's `next` page by page (150 hits were 100: the cursor was dropped, which also cut the Spring Data derived queries); a `next` that does not advance is a `DecodeException`. Refs OliviaDB/oliviadb#306
- A native change stream does not fail on the change of an erased data subject: the CHANGE frame has no node (the erased flag, then the node's path, type and key after `parent`, `native-protocol.md` 6.2), and `NativeClient.Change.toJson()` gives the HTTP record with `"erased": true`, no `before` or `after`; it threw "a change without a node" at the same frame at every resubscribe. Needs server 0.5.4 for the node identity: a server before 0.5.4 sends the frame without it, which 0.5.4 of this client did not decode (corrected in 0.5.5). Refs OliviaDB/oliviadb#308
- `tools/natives.sh` refuses a Linux JNI library that carries debug info; the core's release libraries are stripped from 0.5.4, which takes about 80 MB per Linux platform out of the DL/I jar. Refs OliviaDB/oliviadb#274
- Spring Data `save` and `saveAll` of an entity that carries no new-or-stored signal (a generated record has no
  `@Version` and is not `Persistable`) insert it, and an existing key is a `DuplicateKeyException` instead of a silent
  overwrite of the aggregate; `upsert` and `upsertAll` are the explicit overwrite. Refs OliviaDB/oliviadb#250
- Spring Data repositories work on a profile without `as_of allowed`: `count()`, `findAll()`, `streamAll()`,
  `findAll(Pageable)`, a second `Window`, `findByIdStartingWith` and `findByIdBetween` read their continuations without
  `as_of` when the server refuses it (403), and so do `ListReq.all()`, `count()`, `sum`, `min`, `max` and `include`.
  Refs OliviaDB/oliviadb#252
- `findByIdBetween` compares string keys in the server's UTF-8 byte order, not `String.compareTo`'s UTF-16 order, also
  for code generated with `Comparator.naturalOrder()`. Refs OliviaDB/oliviadb#254
- The Jackson modules (2 and 3) read generated models back: `Children` is an array, or `null` when the model was read
  without its subtree, and `@RequestBody` of a model works; `findAndRegisterModules()` finds the module (`ServiceLoader`).
  Refs OliviaDB/oliviadb#267
- `oliviadb.client.schema-check=warn` does not stop the start when the server is down (it logs); `fail` also stops the
  start when the check cannot run, works with only `native-address` (the server's layout registry is asked for the code's
  layouts), and finds the schema constants of a generated `*NativeDb` or `*HttpDb` (the plain `*Db` of the same package
  for code generated before they carried them). Refs OliviaDB/oliviadb#271
- Exception translation: 403 is `PermissionDeniedDataAccessException`, 404 `DataRetrievalFailureException`, 400, 413 and
  422 `InvalidDataAccessApiUsageException`, 429 and 503 `TransientDataAccessResourceException`, 410 and 412
  `OptimisticLockingFailureException`, at a commit and in repositories alike (an `AggregateExceptionTranslator` is
  registered for `@Repository` beans); a failed `check` is the `ConditionFailedException` subtype, distinct from a lost
  update. The docs say that reads are outside the transaction. Refs OliviaDB/oliviadb#249
- `NativeClient.connectTls` and `NativePool.tls` give up a TLS handshake after the caller's timeout, not after a fixed
  10 seconds. Refs OliviaDB/oliviadb#296
- A typed `put` writes the whole node: an optional field that is `null` is sent as `null` and clears the field of a node
  that exists (it was left out of the body and the old value stayed), as the Python and TypeScript clients do. Refs OliviaDB/oliviadb#256
- A typed tree read that the server cut (a listing `each(n)` stopped, or the 1000 nodes of a tree) is not complete:
  `Children.isRead()` is false for its lists, the new `Children.isCut()` is true, and `next()` says where each cut listing
  goes on (an empty text for a listing the cut stopped before its first node), so an empty list of a cut tree is no longer
  read as "no children". The Jackson modules still write the lists a cut tree holds. Refs OliviaDB/oliviadb#266
- `OliviaDbFixtures.loadNdjson` (also the container's and a fresh tenant's) and `Db.insertMany`: a batch that the default
  `txn scope aggregate` refuses because it writes several aggregate records (403, nothing applied) is sent again as one
  transaction for each run of the same root (`RootBatches`), so a fixture or a bulk insert of several roots loads instead
  of failing whole. Refs OliviaDB/oliviadb#269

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
