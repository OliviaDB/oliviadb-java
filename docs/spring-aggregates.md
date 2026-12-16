<!-- SPDX-License-Identifier: Apache-2.0 -->
# Typed aggregates in Spring

## Native connection and readiness

With `oliviadb.client.native-address`, the starter supplies a TLS
`NativePool` as a `NativeTransport` bean. Use a generated `Db` with a
`NativeTransport` constructor. The pool replaces a closed connection on
demand. A write whose outcome is unknown is not replayed; read the affected
data before deciding whether to retry.

By default, startup opens and authenticates the native connection. Set
`oliviadb.client.connect-on-start=false` to defer that step to the first
request or health check. When both transports are configured, aggregates
use native and health checks both. With Spring Boot Actuator's probes,
the default readiness group adds `oliviaDbClient` (as well as
`readinessState`); liveness does not depend on the database. Explicit
readiness include or exclude settings take precedence. See the [Spring Boot
Actuator health groups and probes reference](https://docs.spring.io/spring-boot/reference/actuator/endpoints.html#actuator.endpoints.kubernetes-probes).

## Optional settings and HTTP authentication

Empty or whitespace-only client properties are treated as unset. For example,
`oliviadb.client.native-address=${OLIVIADB_NATIVE_ADDRESS:}` does not enable
native mode when the variable is missing. An unset `ca-file` uses the JVM's
trusted roots; it does not open a file.

HTTP health checks `GET /readyz` for service readiness, then uses the
configured credentials on `GET /v1/data/catalog` (see the server OpenAPI
operations “ready” and “data_catalog”). The catalog request must succeed;
an invalid key (401) or denied access (403) reports DOWN. This checks access,
not schema compatibility: generated models validate layout on reads.
Use Spring Boot 4.2; the starter does not support Boot 3.x.

## Aggregate transactions

Use `@Transactional("aggregateTransactionManager")` for writes through
`AggregateTemplate`. `REQUIRED` joins an existing transaction. `REQUIRES_NEW`
suspends it, commits or rolls back independently, then resumes the outer
transaction. `NOT_SUPPORTED` runs outside the suspended transaction. `NESTED`
is not supported: the server has no savepoints. See the [Spring Framework
reference, Transaction Propagation](https://docs.spring.io/spring-framework/reference/data-access/transaction/declarative/tx-propagation.html).

If a participating `REQUIRED` scope marks the transaction rollback-only,
the outer scope cannot commit, even if it catches the inner exception. Its
commit attempt throws `UnexpectedRollbackException` and sends no writes.
This is the rollback-only behavior described in the Spring Framework
reference, Transaction Propagation, “Understanding `PROPAGATION_REQUIRED`”.

Writes are buffered until commit. **Reads are outside the transaction**: a read
in a `@Transactional` method (`template.get`, `find`, `tree`, `list`, a
repository's `findById`) goes to the server at once, sees what is committed and
not the writes the method has buffered (no read-your-writes), and does not
acquire a snapshot, so two reads of one transaction may see different versions.
To act on what a method read, put the condition in the commit:
`template.unchangedSince(path, version)` with the version from `getVersioned`,
or a `check` of the transaction.

* **Reactive return types are refused.** `aggregateTransactionManager` is not a reactive
  transaction manager: its transaction belongs to the calling thread, while the writes of a
  method that returns a `Mono`, `Flux` or other reactive type run later, at subscription, on other
  threads. `@Transactional` on such a method fails at the call with `IllegalTransactionStateException`
  ("AggregateTransactionManager is not reactive") instead of committing an empty transaction around
  the assembly of the pipeline and leaving the writes outside any transaction. In a WebFlux
  application make the method return a plain value (run it on `Schedulers.boundedElastic()`), or
  open the transaction inside the pipeline with `AggregateTransactionManager.executeAndReturnCommit`.
  The check finds the method by the name Spring gives the transaction (`Class.method`): an overload
  with a reactive return type refuses the others of the same name too.

### Exceptions

A refusal of the server is the same Spring exception at a commit, in a
repository, and in a `@Repository` bean (the starter registers an
`AggregateExceptionTranslator`, a `PersistenceExceptionTranslator`); the server's
`OliviaDbException` is its cause. The template's own reads throw the
`OliviaDbException`.

| Status | Exception |
| --- | --- |
| 403 | `PermissionDeniedDataAccessException` |
| 404 | `DataRetrievalFailureException` |
| 409 | `DuplicateKeyException`; one that a unique index refused is a `DuplicateIndexKeyException` (a subtype) with `index()` and `existingPath()` |
| 412, 410 | `OptimisticLockingFailureException`: the node changed since it was read, or the version is older than the history kept |
| 412 of a failed `check` | `ConditionFailedException`, a subtype of the one above, with `field()`, `path()` and `expected()`. A refusal of the data ("account closed", "insufficient funds"), not a lost update: catch it first |
| 400, 413, 422 | `InvalidDataAccessApiUsageException` |
| 429, 503 | `TransientDataAccessResourceException`: nothing was applied, try again later |
| 504, a connection lost after the request was sent | `OutcomeUnknownDataAccessException`: the write may have been applied; read before writing again. Not transient, not a `DataAccessResourceFailureException`: a retry can apply it twice |
| others | `DataAccessResourceFailureException` |

## Spring Data repositories

Add `com.olivia-db:spring-data-oliviadb:0.5.5` alongside the starter.
Use `com.oliviadb.data.aggregate.AggregateRepository` for generated aggregate
roots. This is separate from the DL/I repositories and from the starter's
existing abstract `com.oliviadb.spring.client.AggregateRepository` class.

Declare the interface and one mapping per generated root type. The mapping
names the id property for Spring Data sorting and binds the generated paths,
new-root record and optional indexes. In this example the schema declares a
non-unique `shelves_by_label` index that returns Shelf roots. Import the
generated types from your application's schema package.

```java
import com.oliviadb.client.dsl.Many;
import com.oliviadb.data.aggregate.AggregateMapping;
import com.oliviadb.data.aggregate.AggregateRepository;
import com.oliviadb.data.aggregate.EnableAggregateRepositories;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

interface Shelves extends AggregateRepository<Shelf, String> {
    List<Shelf> findByLabel(String label);
    List<Shelf> findByIdBetween(String first, String last);
    Optional<Shelf> findFirstByIdGreaterThan(String id);
}

@SpringBootApplication
@EnableAggregateRepositories
class Application {
    @Bean
    AggregateMapping<Shelf, String> shelfMapping() {
        return AggregateMapping.of(Shelf.class, String.class, "id",
                Shelf::id, Shelf::key, Shelf.all(),
                s -> new Shelf.New(s.id(), s.label(), s.count()))
            .withKeyRanges(Comparator.naturalOrder()) // ASCII ids, in server key order
            .withManyIndex("label", String.class,
                label -> Many.of("shelves_by_label", Shelf.TYPE, label));
    }
}
```

Configure `oliviadb.client.url` or `oliviadb.client.native-address` as above.
The generated profile must grant get, list, insert, update of the insert
model's fields, and delete. Use the typed template directly for a restricted
profile that doesn't grant CRUD.

| Contract | How it runs |
| --- | --- |
| `findById`, `existsById`, `findAllById` | Read roots by key. Missing ids are not returned. |
| `save`, `saveAll` | A new entity is inserted with the children it holds (the generated mapping's `withChildren` inserts each child type the profile may insert, in the same transaction; a child type it cannot insert, or an entity of a mapping without `withChildren` that holds children, is refused with `InvalidDataAccessApiUsageException`, never dropped); an existing key is a `DuplicateKeyException`; one that is stored is updated. New or stored is told by `Persistable#isNew`, or by a `@Version` that is null (a record with neither, such as a generated one, is always new): `save` of it never overwrites an existing aggregate. Returns the submitted model; no generated keys. |
| `upsert`, `upsertAll` | The server's transaction `put` writes the root over a stored one, or inserts it: the fields the model has are set, children are not replaced. The explicit overwrite for an entity without a version. |
| `delete`, `deleteById`, bulk deletes | Delete roots and their subtrees. Absent ids are ignored. `deleteAll()` enumerates visible roots. |
| `findAll`, `count`, `streamAll` | Traverse server listing cursors; `count()` and `sum` also work on the starter's default transport, the native pool (OliviaDB/oliviadb#317). Streams are lazy and sequential. |
| `findAll(Pageable)`, `findSlice(Pageable)` | Traverse cursors to reach the offset. A `Page` continues through the listing for an exact total; a `Slice` only checks whether another item exists. Only ascending database key order or unsorted requests are accepted. |
| `findAll(ScrollPosition, Limit)` | Spring Data `Window` scrolling mapped to server listing continuation tokens (`KeysetScrollPosition`) and snapshot versions (`as_of`), or offset traversal (`OffsetScrollPosition`). Works with `WindowIterator`. Backward keyset scrolling is refused with `IllegalArgumentException`. |
| `findAllAfter` | Use `next` to resume directly, without scanning prior pages. Pass the first page's `version` to keep that snapshot. |

An individual write or batch joins `aggregateTransactionManager`; without
an active transaction, the repository starts one. A batch that exceeds the
profile's transaction scope or size fails in full, rather than committing
chunks. Paging beyond the first page at a stable snapshot requires the
profile's `as_of` grant and retained history; without that grant (a profile
that does not say `as_of allowed`) the same reads work and read each page as
the data are then, not as one snapshot, so a node written meanwhile may be read
or missed. `count()`, `findAll()`, `streamAll()`, `findAll(Pageable)`, a
`Window` and the derived queries do not need the grant. `findAllAfter(cursor,
limit, version)` and `@AsOf` ask for a version and do. Large offsets and full
counts are expensive.

### Optimistic locking (`@Version`) and auditing

* **`@Version`.** A `Long` or `long` field or record component annotated with
  `org.springframework.data.annotation.Version` is detected automatically on
  the mapped model (without needing `withReadVersion`). Reads (`findById`,
  listings, scroll windows) and standalone `save`/`saveAll` commits populate it
  with the node's server commit version, and `save`/`delete` automatically send
  `unchangedSince` in the transaction; a stale write fails with
  `OptimisticLockingFailureException`. `withReadVersion` remains supported to
  supply a version accessor explicitly.
* **Auditing.** Fields or record components annotated with `@CreatedDate`,
  `@LastModifiedDate`, `@CreatedBy`, and `@LastModifiedBy` are populated on
  `save` and `saveAll` (for both Java records and mutable classes) using an
  optional `AuditorAware<?>` bean and an optional `DateTimeProvider` bean.
  Creation metadata is set when the entity is new and preserved on updates.

### Derived queries and generated repositories

Derived methods are checked when Spring creates the repository. Equality can
use the full id, a configured leading component of a composite key, or a
configured unique or many index that returns roots. Scalar-key ranges support
`GreaterThan`, `LessThanEqual`, inclusive `Between`, and `StartingWith`
(`findByIdStartingWith(String prefix)` over ascending `String` keys, bounded
with a UTF-8 prefix upper bound and exact lower-endpoint lookup at the
listing's snapshot). `Top` / `First` bounds results; for listings it also
bounds the page request, while a many index returns all matching hits before
the client applies the limit. Range, prefix, and leading-key-part queries also
support returning `Window<M>` with `ScrollPosition` (and optional `Limit`).
Missing index bindings, unindexed filters, compound predicates, property
sorting, and projections fail at initialization. Index lookups do not take a
historical version.

Run `oliviadb codegen <schema>.olv --lang java --profile <profile> --spring --out <dir>`
to generate `<Aggregate>Repository` interfaces and a `<Schema>Repositories`
`@Configuration` class with `AggregateMapping` beans for every root aggregate
whose profile grants full CRUD. Child collection changes still go through
`AggregateTemplate`.

The generated `@Configuration` names its beans after the aggregates
(`customerMapping`, `customerRepository`), so they can collide with beans of
the application. A bean of your own with the same name (`@Component
CustomerMapping`) fails the start with `BeanDefinitionOverrideException`: give
yours another name (`@Component("customerMappingOfMine")`). The generated
package is a sub-package of the one you scan: put `@EnableAggregateRepositories`
on one class of the parent package only (`basePackageClasses` naming two
repositories of the same generated package registers each of them twice), and
exclude the generated package from component scanning
(`@ComponentScan(excludeFilters = ...)`) when it holds beans you declare
yourself. The `Db` bean has the class of `oliviadb.client.db-class` (for
example the generated `BankNativeDb`), so that class can be injected, and
`Db` too. OliviaDB/oliviadb#317.

### Testing with `@ServiceConnection`

With `com.olivia-db:oliviadb-testcontainers` and
`org.springframework.boot:spring-boot-testcontainers`, annotating an
`OliviaDbContainer` with `@ServiceConnection` registers
`OliviaDbConnectionDetails` automatically (native address, HTTPS URL, CA
certificate, and the default principal's API key). `OliviaDbFixtures.loadNdjson`
loads NDJSON seed operations through `POST /v1/txn` (a batch of several roots that `txn scope aggregate` refuses is sent again per root), and
`OliviaDbContainer.freshTenant(principal)` mints an isolated tenant bearer JWT
without restarting the container.

References: [Spring Data Commons repository interfaces](https://docs.spring.io/spring-data/commons/reference/repositories/definition.html),
[query keywords](https://docs.spring.io/spring-data/commons/reference/repositories/query-keywords-reference.html),
[scrolling](https://docs.spring.io/spring-data/commons/reference/repositories/scrolling.html),
[object mapping](https://docs.spring.io/spring-data/commons/reference/object-mapping.html),
[auditing](https://docs.spring.io/spring-data/commons/reference/auditing.html),
[Spring Boot Service Connections](https://docs.spring.io/spring-boot/reference/testing/testcontainers.html#testing.testcontainers.service-connections),
and the OliviaDB OpenAPI operations `aggregate_txn`, `aggregate_get` and `aggregate_lookup`.

The [contract test](../dli/spring-data-oliviadb/src/test/java/com/oliviadb/data/aggregate/AggregateRepositoryContractTest.java)
and [extensions test](../dli/spring-data-oliviadb/src/test/java/com/oliviadb/data/aggregateext/AggregateContractExtensionsTest.java)
run repositories on HTTP and native TLS and check rollback, paging, `Window`
scrolling, prefix queries, lookup, `@Version` optimistic locking, auditing,
`--spring` codegen, and refusal of unindexed queries.
