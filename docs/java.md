<!-- SPDX-License-Identifier: Apache-2.0 -->
# Java: DL/I API, segment mapping, code generator, Spring Boot

Maven modules under `dli/` of `oliviadb-java` (groupId `com.olivia-db`, packages `com.oliviadb.*`, Java 17), over OliviaDB's DL/I C ABI
through JNI (library `oliviadb_dli_jni`, built from the core repository's `oliviadb-dli-jni` crate, one native method
per C ABI call; system property `oliviadb.jni.lib` or `OLIVIADB_JNI_LIB` names the file, else the copy in the jar of `oliviadb-dli` is used).

| artifact | what |
|---|---|
| `oliviadb-dli` | (on Maven Central; the jar carries the JNI library per platform, see its [README](../dli/oliviadb-dli/README.md); Apache-2.0) `OliviaDbSystem` (store, DBD/PSB library, HALDB partitions and control statements, `registerOlvhash1(module)`: OliviaDB's own randomizing module for HDAM and PHDAM databases whose RMNAME= module, or with `"*"` every module, is not otherwise registered; such a database is refused otherwise), `DliProgram` (a scheduled PSB: sync point, backout, normal and abnormal end), `Pcb` (the mask as the program sees it; raw calls returning the status, typed calls throwing `DliException` subclasses for GE, GB, II and abends), `SsaList`, `Path` |
| `oliviadb-embedded` | The aggregate engine in the JVM for tests and tools (`Embedded`, `EmbeddedClient`; `new Db(client)` runs typed code unchanged), over the JNI library `liboliviadb_embedded_jni` the jar carries per platform; see its [README](../oliviadb-embedded/README.md) |
| `oliviadb-dli-mapping` | `@Segment` records: `@Field` (offset, length, CHAR/PACKED/ZONED/BINARY/HEX, scale, sign), `@Key` (with the DBD field name), `@When` (a REDEFINES variant's fields, present only when the discriminator has one of the values); `SegmentMapper` reads and writes them and makes typed calls; `Codecs` refuse invalid digits and signs and values that do not fit. `com.oliviadb.dli.codegen.Generator` writes the records from a semantic catalog (`oliviadb-catalog` JSON: copybook layouts bound to segments, 88-level values as constants; DBD FIELD statements for unbound segments) |
| `oliviadb-cobol4j` | COBOL data-item codecs and record helpers for Java applications reading and writing mainframe record layouts alongside `oliviadb-dli-mapping` |
| `oliviadb-codegen-maven-plugin` | goals `oliviadb-codegen:generate` (`catalog`, `packageName`, `outputDirectory`) and `oliviadb-codegen:generate-dbd` (generate `@Segment` records and Spring Data repositories directly from DBD/PSB sources) in `generate-sources` |
| `oliviadb-spring-boot-starter` | Spring Boot 4.2 (for 3.5: `oliviadb-spring-boot3-starter`, same sources, [Spring Boot versions](spring-boot-versions.md)) auto-configuration for `oliviadb.data-dir` (the DL/I part needs `oliviadb-dli-mapping` among the application's own dependencies: the starter does not bring the DL/I engine and its native libraries; `oliviadb.library` resource location of the DBD/PSB sources, `oliviadb.runtime`, `oliviadb.sync`, `oliviadb.online`, `oliviadb.partitions`, `oliviadb.haldb-control`, `oliviadb.lock-wait-retries/-millis`, `oliviadb.randomizers.[*]=OLVHASH1` or `oliviadb.randomizers.MODULE=OLVHASH1`: OliviaDB's own randomizing module for HDAM and PHDAM databases whose RMNAME= module is not registered, which are otherwise refused): `OliviaDbSystem`, `DliTemplate`, `OliviaDbTransactionManager`, `DliExceptionTranslator`, health indicator `oliviadb` (with spring-boot-health), Micrometer meters `oliviadb.dli.calls` (timer; tags psb, pcb, function, status) and `oliviadb.dli.lock.waits`. Repositories: `@DliRepository(psb, pcb)` interfaces extending `DliCrudRepository<T, K>` (findById, existsById, findAll, count, save, deleteById, findChildren and insertChild under a path of parent keys), found by `@EnableDliRepositories`; further methods as default methods |
| `oliviadb-spring-boot-starter-test` | (Boot 3.5: `oliviadb-spring-boot3-starter-test`) `@OliviaDbTest`: a Spring Boot test with a store in a fresh temporary directory and each test in a transaction that is rolled back |
| `spring-data-oliviadb` | (Boot 3.5: `spring-data-oliviadb-boot3`) Spring Data on Spring Data Commons: aggregates (a root `@Segment` with `@Child` collections), `OliviaDbRepository`, derived queries, paging, projections on field-sensitive PCBs, a program generated from the mapping; see [Spring Data OliviaDB](#spring-data-oliviadb) and [spring-data.md](spring-data.md) |

Transactions are DL/I units of work: the PSBs a transaction uses are scheduled at first use;
commit ends them normally, rollback abnormally (updates discarded). Outside a transaction
each `DliTemplate.execute` is its own unit of work. II becomes `DuplicateKeyException`, GE
`EmptyResultDataAccessException`, a deadlock victim's U0777 `DeadlockLoserDataAccessException`,
lock waits that ran out `CannotAcquireLockException`.

```java
try (OliviaDbSystem sys = OliviaDbSystem.open(Path.of("/var/lib/oliviadb/bank"));
     DliProgram p = sys.schedule("ACCTPSB", Runtime.EBCDIC)) {
    var acct = SegmentMapper.of(Acct.class, Runtime.EBCDIC);
    Acct a = acct.getUnique(p.pcb(1), SsaList.of("CUST").qualify("CNO", Op.EQ, "C00001").ssa("ACCT"));
    p.sync();
}
```

Text fields, keys and search arguments given as `String` are written in the runtime's code page: IBM037 for
`Runtime.EBCDIC`, ISO-8859-1 for `ASCII_BE` and `ASCII_LE`. A character the code page cannot hold (`€`, `Ł`,
Cyrillic, CJK) is refused with an error that names the field, the character and the code page; it is never
replaced.

## Evidence

* `ReferenceSuiteTest` runs the reference suites' call scripts (ul1, cmd, fld, ckp) through
  the Java API and rebuilds the driver's listing: 651 lines identical to the reference runs'
  outputs (`OLIVIADB_IMS_REF`; skipped without).
* `MappingReferenceTest`: the ul1 database loaded from records (packed balances, zoned
  dates); every customer, account and transaction segment, read in hierarchic sequence, is
  byte for byte the I/O area the reference run printed, and those bytes read back as the
  records.
* `CodecsTest` (sign codes and refusals, z/Architecture Principles of Operation,
  "Decimal-Number Formats"), `GeneratorTest` (records generated from `oliviadb-catalog`'s output
  for the catalog's own test programs compile and map the copybook layout, variants under
  their type only), `GenerateMojoTest`.
* `Ul1ReferenceTest` (starter): the ul1 load as repository calls (save, insertChild under
  parent keys); the database read in hierarchic sequence is byte for byte the reference
  run's READ output. `RepositoryTest`, `TransactionsTest` (commit, rollback by exception
  and by rollback-only, auto-commit outside transactions, health, call metrics) on a
  database written for the tests.

Build and test: `./check.sh` in the `oliviadb-java` repository builds all modules and runs the
tests (with `OLIVIADB_CORE` pointing at the core checkout, or `OLIVIADB_JNI_LIB` for a prebuilt
JNI library, and `OLIVIADB_IMS_REF` for the reference comparisons). Dependencies: Jackson (Apache-2.0), Maven plugin API
(Apache-2.0, provided), Spring Boot 4.2 / Spring Framework 7.1, Spring Data Commons 4.2 (Boot 3 modules: Spring Boot 3.5 / Framework 6.2 / Spring Data Commons 3.5) and Micrometer (Apache-2.0),
JUnit 6 (EPL-2.0, tests).

## Spring Data OliviaDB

`spring-data-oliviadb` (package `com.oliviadb.data`) is a Spring Data module in the way the document
stores have theirs: a mapping context on Spring Data Commons (`OliviaDbMappingContext`,
`OliviaDbPersistentEntity`, `OliviaDbPersistentProperty`), a template (`OliviaDbTemplate`), repositories
(`OliviaDbRepository`, `@EnableOliviaDbRepositories`, `PartTreeOliviaDbQuery`) and a Spring Boot
auto-configuration over the starter's `DliTemplate` and `OliviaDbTransactionManager`.

* **The class is the copybook.** A `@Segment` record or class defines the record layout
  with `@Field`/`@Key`/`@When` (the mapping module's annotations); `@Child List<X>` holds
  the dependents of type X. The layout is a `SegmentLayout` (`OliviaDbPersistentEntity.layout`,
  `OliviaDbTemplate.layout`) in the form of the layout registry's draft (`spec/schema.md` 4.1):
  node type, length, fields (number in offset order, name, offset, length, encoding
  `char(ccsid)`/`zoned`/`packed`/`binary-be`/`binary-le`/`bytes`, scale, sign) and variants
  (discriminator, values, fields). Its identity is the SHA-256 of the canonical JSON (`id()`
  is `sha256:<hash>`); the canonical form leaves out the `source` (`registrationJson()` adds
  `{"kind":"java","name":<class>,"text":<the mapping>}`, the text being the class's
  `@Segment` and one `@Field` line per field, with its `@When`), so Java names do not change
  it. `WriterLayoutHook` is called with the layout and the variant the object is before every
  ISRT and REPL; `RegistryLayoutHook` (always installed; `oliviadb.data.record-layouts`) gives
  the class's layout as the call's layout (`DliProgram.callLayout`, below): the store's
  registry keeps it with its text, and the call records its local number and variant with
  the stored version (`spec/schema.md` 4.3), in process and through a DL/I server alike.
  `OliviaDbSystem.exportJson` shows the segments decoded by those layouts.
* **A call site's layout.** `DliProgram.callLayout(pcb, json, variant)` (C ABI 16,
  `oliviadb_call_layout`) gives the layout of the next call's I/O area through database PCB
  `pcb` (1-based), as JSON of `spec/schema.md` 4.1 with its `source` (`kind`, `name`, `text`:
  the copybook a host compiled the I/O area from), and the REDEFINES variant the writes record
  (1-based, -1 for none). It returns the layout's local number (the same layout, the same
  number) and works the same in process and in client mode; a PCB or segment the program
  does not have is refused with `IllegalStateException`. `OliviaDbSystem.registerLayout` stays
  for a store opened in process; a DL/I server refuses it.
* **The program is generated.** The mapping, not a PSB of the library, decides what the
  repositories see: per aggregate a PCB for navigation and one for updates by key, per
  `@Indexed` property used by a query a PCB with `PROCSEQ=`, per projection a PCB with
  `SENFLD`s. They form two PSBs with the same PCBs, `<prefix>A` (PROCOPT=A; projections G)
  and `<prefix>G` (PROCOPT=G), `oliviadb.data.psb-prefix` (default `OLVSD`). They are defined
  and scheduled once when the context has started, so a PSB the DBDs refuse (an unknown
  field, index or segment) stops the application with the generated source in the message.
* **Units of work.** Inside a transaction the transaction's program is used: `<prefix>G` in
  a read-only transaction, `<prefix>A` otherwise; an update in a read-only transaction is
  refused. Outside one each call schedules a program of its own (G for reads), and a
  `Stream` keeps its program until it is closed or read to the end. Repository reads are
  `@Transactional(readOnly = true)`, writes `@Transactional`. Commit is the sync point,
  rollback ends the programs abnormally (their updates are discarded).
* **Lazy children, counted calls.** A `@Child` list is read when first used, with
  `GN parent*V child` on the PCB that read the parent: V keeps the call under the parent's
  occurrence, each child becomes the parentage for its own children, the list ends with GE.
  Nested loops over customers, accounts and transactions therefore make one call per
  segment and one per collection end and nothing else (`AggregateTest`,
  `Ul1AggregateTest` count them with the call observer). When another call moved the PCB in
  between, the cursor repositions (a GU qualified on the keys from the root, occurrences of
  non-unique keys counted level by level) before it goes on.
* **Saving an aggregate** compares it with what was read in the unit of work: REPL (after a
  GHU) of segments whose bytes differ, ISRT of new ones, DLET of those no longer in their
  list; a list never read is unchanged by definition and costs nothing. An aggregate not
  read in the unit of work is compared with the database. `insert` writes every segment
  (II becomes `DuplicateKeyException`).
* **Derived queries** are planned when the repository is created: conditions on the root's
  key (equal, greater, less, between, starting with) qualify the root SSA; else conditions
  on an `@Indexed(index, field)` property read through the secondary index (PROCSEQ)
  qualified on its search field; other conditions filter what the calls return
  (characters compared by their bytes in the program's character set). A query with
  neither, or with `Or`, is refused at startup with the method's name unless it has
  `@Scan`. Results: aggregate, `Optional`, `List`, `Stream`, `Slice`, `Page`, `Window`,
  count, exists. Sorting is the database's own (key or index sequence).
* **Paging.** `Slice`/`Page` read one root ahead to tell whether more follow; within one
  unit of work the next page of the same query goes on from the PCB's position (no reading
  from the start). `Window` with a keyset position qualifies on the last key (key-sequenced
  databases), with an offset position it skips.
* **Projections.** A closed interface or DTO projection reads only its properties (and the
  key and the filtered properties): its PCB has a `SENFLD` per field, laid out one after
  another.
* **As of.** A `@AsOf long version` parameter runs the query in a read-only program
  scheduled at that OliviaDB commit version (`oliviadb_schedule_at`), outside the transaction;
  `OliviaDbTemplate.asOf(version)` does the same for the template. Versions for a source time
  exist only for databases fed by change capture (`OliviaDbSystem.versionAt`); the C ABI gives no
  version for local commits.
* **Errors** go through the starter's translator: II `DuplicateKeyException`, deadlock
  `DeadlockLoserDataAccessException`, lock waits `CannotAcquireLockException`, other
  statuses `DataIntegrityViolationException`; misuse (an update in a read-only transaction,
  children read after their unit of work ended, a sort the database does not do)
  `InvalidDataAccessApiUsageException`.

Tests (`spring-data-oliviadb`, `@OliviaDbTest`): `AggregateTest` (read back, nested iteration with
the calls counted, dirty tracking with the calls listed, occurrences of non-unique keys),
`QueryTest` (key and index plans, filters, slices going on from the position, pages,
windows, projections and their PCBs), `TransactionsTest` (rollback, the read-only program,
reads at a version), `RefusalTest` (a planless query stops the application, naming the
method), `LayoutTest` (canonical form, variants, hash), `Ul1AggregateTest` (the ul1 suite's load
through aggregates is byte for byte the reference run's READ output; `OLIVIADB_IMS_REF`).

## Open

`@AsOf` by time for databases updated locally (no C ABI call gives the commit version of a
local unit of work); keyset paging in an index's sequence; projections of child segments;
derived queries on dependents' fields; `@Child` collections other than `List`; an FFM
backend for JDK 22+.
