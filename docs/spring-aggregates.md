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

## GraalVM native image

The starter's ahead-of-time processing adds the runtime hints for the model's classes (and writes their names, which
a native image reads instead of scanning the class path), for the classes of the package of
`oliviadb.client.db-class` and for DL/I repository interfaces. The annotation processor writes GraalVM reachability
metadata (`META-INF/native-image/oliviadb-model/`) for each `@Aggregate`, `@Child` and `@Projection` class; the
client jar carries its own. Without the annotation processor or the starter, list the model's classes in your own
reflection configuration.

## A token that expires

`oliviadb.client.token` is one string and ends when the token does. Give the source of tokens instead, in one of
three ways; the HTTP client and the native pool then ask it again shortly before a JWT's `exp` and after a 401.

- A bean of `com.oliviadb.spring.client.OliviaDbTokenSupplier` (a `Supplier<String>`).
- With `spring-security-oauth2-client` on the class path, `oliviadb.client.oauth2-registration-id` names a
  `client_credentials` registration (`spring.security.oauth2.client.registration.<id>.*`); its token endpoint
  is asked each time a new token is needed.
- `getToken()` of an `OliviaDbConnectionDetails` bean of your own is asked again each time.

The source gives the service's own token, never the current user's: the client keeps the token until
shortly before it expires, or a 401, and shares it between all threads, so a source that reads
`SecurityContextHolder` would send one user's token with another user's request.

A token bean wins over `token` and `api-key`. `db-class` clients and the health indicator use the same client, so
readiness stays up when a token ends.

## Optional settings and HTTP authentication

`oliviadb.client.url` takes the nodes of a high-availability pair, separated by commas or as a YAML list
(`OliviaDbClient.Builder.node(URI)` adds one in code). A retryable 503 moves the client to the node it names as
primary when that node is in this list, else to the next one; an address that is not in the list is not followed, so
the credentials go only where the application is configured to send them.

Empty or whitespace-only client properties are treated as unset. For example,
`oliviadb.client.native-address=${OLIVIADB_NATIVE_ADDRESS:}` does not enable
native mode when the variable is missing. An unset `ca-file` uses the JVM's
trusted roots; it does not open a file.

HTTP health checks `GET /readyz` for service readiness, then uses the
configured credentials on `GET /v1/data/catalog` (see the server OpenAPI
operations “ready” and “data_catalog”). An invalid key (401) reports DOWN. A key
that may not read (403, a service that only writes) is not DOWN for that: the
detail `catalog` says "not checked", and readiness follows `readyz` and the
native connection. The startup schema check reads the catalog (with `url`) or the
layouts, so it needs the `read` scope: without it `schema-check=warn` logs that
the key has no read scope, and `fail` stops the start. Give such a key `read`, or
set `oliviadb.client.schema-check` to `warn` or `off`.
Use Spring Boot 4.2 (`oliviadb-spring-boot-starter`) or Spring Boot 3.5 (`oliviadb-spring-boot3-starter`): see
[Spring Boot versions](spring-boot-versions.md).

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

### Which transaction manager `@Transactional` gets

With the DL/I side and the typed client in one application there are two managers,
`transactionManager` (DL/I) and `aggregateTransactionManager`. Since 0.6 the aggregate one is the
primary, so an unqualified `@Transactional` reaches the typed client's writes; a DL/I method names its
manager (`@Transactional("transactionManager")`). Set
`oliviadb.client.primary-transaction-manager=dli` to keep the 0.5 choice. Which of the three
repository models to use: `AggregateTemplateRepository` (hand-written, on `AggregateTemplate`), the
Spring Data `AggregateRepository` (generated with `codegen --spring`), or the DL/I `OliviaDbRepository`
(`@Segment` classes).

### Which enable annotation, and upgrading from 0.5

| Model | Repository type | Enable annotation |
|---|---|---|
| Typed client, hand-written | `AggregateTemplateRepository` (starter) | none: a bean |
| Typed client, generated (`codegen --spring`) | Spring Data `AggregateRepository<M, ID>` | `@EnableAggregateRepositories`; the generated `<Schema>Repositories` registers itself next to `oliviadb.client.db-class` |
| DL/I, Spring Data | `OliviaDbRepository` | `@EnableOliviaDbRepositories` |
| DL/I, starter | `DliCrudRepository` | `@EnableDliRepositories` |

Upgrading from 0.5: the starter's base class `com.oliviadb.spring.client.AggregateRepository` is
now `AggregateTemplateRepository` (the old name stays as a deprecated subclass, removed in 0.7:
change the `extends` clause and the import); drop `@Import(<Schema>Repositories.class)` when
`oliviadb.client.db-class` is set; name `@Transactional("transactionManager")` on DL/I methods, or set
`oliviadb.client.primary-transaction-manager=dli`.

### `check` and `updateAs` in the template

`AggregateTemplate` has the transaction operations that need no `Txn`: `check(path, w -> w.balance(Order.GE, 0))`
makes the commit fail with `ConditionFailedException` when the comparison does not hold (outside a
transaction it is refused), and `updateAs(path, p -> p.addBalance(-30), Account.Added.BALANCE)` adds to a
field and returns a `Bound` whose `value()` is the field's new value. In a `@Transactional` method the value
exists once the outermost transaction has committed, so return the `Bound` (or read it after the call
returns); `value()` before that fails with a message that says so. Outside a transaction `updateAs` is a
transaction of its own and the value is there when it returns.

### Exceptions

A refusal of the server is the same Spring exception at a commit, in a
repository, and in a `@Repository` bean (the starter registers an
`AggregateExceptionTranslator`, a `PersistenceExceptionTranslator`); the server's
`OliviaDbException` is its cause. The template's reads and writes outside a transaction
raise the same Spring exceptions (`find` answers empty for a 404, and so does a repository's
`findById`); so does its client-side check of a value (a string longer than its field) inside a
transaction. Before 0.6.0 the template threw the client's `OliviaDbException` subtypes outside a
transaction, so code written for 0.5 must change a `catch`:

| Status | 0.5.x outside a transaction | now |
| --- | --- | --- |
| 403 | `OliviaDbException.ForbiddenException` | `PermissionDeniedDataAccessException` |
| 404 | `OliviaDbException.NotFoundException` | `DataRetrievalFailureException` (`find`: empty) |
| 409 | `OliviaDbException.ConflictException` | `DuplicateKeyException` (a unique index: `DuplicateIndexKeyException`) |
| 412 | `OliviaDbException.PreconditionFailedException` | `OptimisticLockingFailureException` (a failed `check`: `ConditionFailedException`; 410 too) |
| 400, 422 (413, 410: the base `OliviaDbException`) | `OliviaDbException.InvalidRequestException` | `InvalidDataAccessApiUsageException` |
| 503 (429: the base `OliviaDbException`) | `OliviaDbException.UnavailableException` | `TransientDataAccessResourceException` |
| 504, connection lost after sending | `OliviaDbException.OutcomeUnknownException` | `OutcomeUnknownDataAccessException` |

`catch (OliviaDbException e)` still works for the cause: catch the Spring exception and read
`getCause()`, or use Spring's exception types as you do for any other data access code.

**No read of your own writes.** A transaction sends its operations at its commit, so a read inside
it cannot see what the transaction wrote. The template refuses such a read: `get`, `find`, `tree`
and `listing` of a node or collection that overlaps a path the transaction has written (the node,
one below it or one above it) throw an `IllegalStateException` that names both paths, instead of
answering "not found". Read before the write, or after the commit. (Reads `@AsOf` a version are
not refused: they read the past.)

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

Add `com.olivia-db:spring-data-oliviadb:0.7.1` alongside the starter.
Use `com.oliviadb.data.aggregate.AggregateRepository` for generated aggregate
roots. This is separate from the DL/I repositories and from the starter's
template-based base class, which is now `com.oliviadb.spring.client.AggregateTemplateRepository`
(0.5's `com.oliviadb.spring.client.AggregateRepository` stays as a deprecated subclass until 0.7;
only its `extends` clause changes).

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
| `findById`, `existsById`, `findAllById` | Read roots by key. Missing ids are not returned. `findAllById` reads the roots in one `batchGet` request per 100 ids, in one snapshot (an entity with a `@Version` component, or a configured version reader, is read id by id, because a batch item carries no version). Tested in `FindAllByIdBatchTest`. |
| `save`, `saveAll` | A new entity is inserted with the children it holds (the generated mapping's `withChildren` inserts each child type the profile may insert, in the same transaction; a child type it cannot insert, or an entity of a mapping without `withChildren` that holds children, is refused with `InvalidDataAccessApiUsageException`, never dropped); an existing key is a `DuplicateKeyException`; one that is stored is updated. New or stored is told by `Persistable#isNew`, or by a `@Version` that is null (a record with neither, such as a generated one, is always new): `save` of it never overwrites an existing aggregate. Returns the submitted model; no generated keys. |
| `upsert`, `upsertAll` | The server's transaction `put` writes the root over a stored one, or inserts it: the fields the model has are set, children are not replaced. The explicit overwrite for an entity without a version. |
| `delete`, `deleteById`, bulk deletes | Delete roots and their subtrees. Absent ids are ignored. `deleteAll()` enumerates visible roots. |
| `findAll`, `count`, `streamAll` | Traverse server listing cursors; `count()` and `sum` also work on the starter's default transport, the native pool (OliviaDB/oliviadb#317). Streams are lazy and sequential. |
| `findAll(Pageable)`, `findSlice(Pageable)` | Traverse cursors to reach the offset. A `Page` continues through the listing for an exact total; a `Slice` only checks whether another item exists. Only ascending database key order or unsorted requests are accepted. |
| `findAll(ScrollPosition, Limit)` | Spring Data `Window` scrolling mapped to server listing continuation tokens (`KeysetScrollPosition`) and snapshot versions (`as_of`), or offset traversal (`OffsetScrollPosition`). Works with `WindowIterator`. Backward keyset scrolling is refused with `IllegalArgumentException`. |
| `findAllAfter` (deprecated since 0.6.0: use `findAll(ScrollPosition, Limit)`) | Use `next` to resume directly, without scanning prior pages. Pass the first page's `version` to keep that snapshot. |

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

### Read-only and append-only mappings

`AggregateMapping.of` needs get, list, insert, update and delete. For a profile that grants less, bind
`AggregateMapping.readOnly(type, idType, "id", Shelf::id, Shelf::key, Shelf.all())` (reads, derived
queries and scrolling) or `AggregateMapping.appendOnly(..., Shelf.all(), m -> new Shelf.New(...))`
(also `save` of a new entity; an existing key is a `DuplicateKeyException`). `delete`, `upsert` and
`save` of an existing entity throw `UnsupportedOperationException` that names the missing grant, so the
call fails where it is written, not as a 403 from the server. `oliviadb codegen --spring` writes these
mappings by itself when the profile grants less (one line says which).

The one limit: `codegen --spring` writes no repository for a root with a composite key (`--spring: no
repository for Posting: its key has 2 parts, and a repository takes a one-part id`), whatever the
profile grants, so it writes no append-only mapping for it either. Write that mapping by hand: the id
type of `AggregateMapping` is yours, so a record of the key parts will do:

```java
public record PostingId(String account, String seq) {}

@Bean
AggregateMapping<Posting, PostingId> postingMapping() {
    return AggregateMapping.appendOnly(Posting.class, PostingId.class, "seq",
            Posting::idOf,                    // the id of a model
            id -> new PostingNode(...),       // the node path of an id
            PostingColl.all(),                // the collection the profile may list and insert into
            p -> new NewPosting(...));        // the insert model
}
```

### Child repositories: `ChildRepository`

A child type (a book under a shelf, a posting under an account) has no repository of its own in
the root's sense: it is read by a composite id and listed under its parent. Bind it with
`AggregateMapping.child` and declare a `ChildRepository<M, ID, P>` (`P` is the parent's id):

```java
public record BookId(String shelf, String isbn) {}

@Bean
AggregateMapping<ShelfBook, BookId> books() {
    return AggregateMapping.child(ShelfBook.class, BookId.class, String.class, "isbn",
            ShelfBook::idOf,                 // the id of a model (a generated model keeps its path)
            BookId::shelf,                   // the parent part of an id
            id -> new BookNode(...),         // the node path of an id
            shelf -> new BookColl(...),      // the collection under a parent
            b -> new NewBook(b.isbn(), b.title(), b.price()))
        .withDelete(id -> new BookNode(...));    // only when the profile grants the delete
}

public interface Books extends ChildRepository<ShelfBook, BookId, String> {}

books.findAllByParent("s1");                                          // all, ascending key order
books.findAllByParent("s1", ScrollPosition.keyset(), Limit.of(50));   // a Window
books.insert("s1", newBook);    // inserts under parent "s1"; existing key -> DuplicateKeyException
books.insertAll("s1", List.of(book1, book2));                         // several under one parent
```

The repository has `findById`, `existsById`, `insert(parent, entity)`, `insertAll(parent, entities)`,
`save`, `saveAll`, `deleteById`, `delete`, `findAllByParent` (list, stream, window), and nothing across
parents, because the server lists a collection only under its parent. A child model built in code has no
server `path`, so pass the parent to `insert(parent, entity)` (or `insertAll(parent, entities)`); an
unknown parent fails with `DataRetrievalFailureException` (404), an existing key with
`DuplicateKeyException`, and both join an active `aggregateTransactionManager` transaction. Calling
`save(entity)` on a model whose id function cannot derive a parent (such as a model constructed without
a `path`) fails with `IllegalArgumentException` naming `insert(parent, entity)`. The mapping reads and
inserts; an update of an existing child and a delete are refused with an `UnsupportedOperationException`
that names the missing grant, until the delete is bound with `withDelete`, so a profile that grants a
child only `get, list, insert` gets a repository that cannot call what it lacks. A window is at most the
profile's limit for that listing. A `ChildRepository` on a mapping of a root, or a root repository on a
child mapping, is refused when the context starts.

Open (OliviaDB/oliviadb#327): the newest N children needs a descending listing in the server
(OliviaDB/oliviadb#324), and until then a posting history is read from the start; derived query
methods and index lookups on a `ChildRepository` are refused when the context starts; counts over a
parent; `codegen --spring` does not write child mappings yet.

### Optimistic locking (`@Version`) and auditing

* **`@Version`.** A `Long` or `long` field or record component annotated with
  `org.springframework.data.annotation.Version` is detected automatically on
  the mapped model (without needing `withReadVersion`). Reads (`findById`,
  listings, scroll windows) and standalone `save`/`saveAll` commits populate it
  with the node's server commit version, and `save`/`delete` automatically send
  `unchangedSince` with `scope: "aggregate"` in the transaction, so the guard covers the root and everything below it:
  a child changed, added or removed since the read refuses a save or a delete of the root (the server reads the
  subtree for this, at most 100 000 nodes, and a profile with `rows` rules on the aggregate cannot use it;
  `template.unchangedSinceAggregate(path, version)` is the same guard for your own code). A stale write fails with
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

### Generated mappings register themselves

With `oliviadb.client.db-class` set to the generated `Db` (for example `BankNativeDb`), the
`<Schema>Repositories` class that `codegen --spring` wrote in the same package is registered
by the auto-configuration of `spring-data-oliviadb`: no `@Import` and no component scan of
the generated package are needed, and a context that already holds the class (scanned or
imported) gets it once. `oliviadb.client.aggregate-mappings=off` turns it off. Only classes of
the `db-class` package itself are looked at, not of the packages below it.

The generated configuration declares one bean per mapping, named `<type>Mapping`
(`customerMapping`). A class of your own is a bean of its class name with a lower-case first
letter, so a `@Configuration class CustomerMapping` is `customerMapping` too. When the context
already holds a bean of the name of any of the generated configuration's bean methods, the
generated configuration is not registered at all (it would fail the start with a
`BeanDefinitionOverrideException`) and a warning names the beans; the mappings you declared
stand, and the generated ones are not there. Excluding the generated package from component
scanning does not keep it out any more: use `oliviadb.client.aggregate-mappings=off` for that
(and write the mappings you need, or `@Import` the generated class yourself).

### Aggregates from DBD, PSB and copybooks

An IMS estate's DBD and PSB sources and the COBOL copybooks of its segments become aggregates with
`oliviadb codegen java --dbd DIR --psb DIR --copybooks DIR --package P --out src/main/java`: a `@Segment` record per
segment (the root's with `@Child` lists of its dependents), an `OliviaDbRepository<Root, KeyType>` per root, and a class per
PSB (`OPERATIONS`: the operations its PROCOPT allows per segment). The Maven goal is
`oliviadb-codegen:generate-dbd`. `--target spring-boot-4` (the default) and `--target spring-boot-3` write the same
source; the target says which Spring Boot line the project is on ([Spring Boot versions](spring-boot-versions.md)). The command, the copybook map and the
mapping description are in the OliviaDB documentation, "Java records from DBD, PSB and copybooks"
(`docs/dli-codegen-java.md` of the core repository). The records are those of the DL/I mapping (`@Field` at an offset,
`PACKED`, `ZONED`, `BINARY`, `@When` for REDEFINES variants).

### Reading a root with its tree: `Fetch`

`findById(id)` reads the root; its child collections are `Children` that report
`isRead() == false`. `findById(id, Fetch.tree())` reads the root with its subtree in one
round trip, and `Fetch.tree(50)` cuts each child collection at 50 children (`Children.isCut()`
and `Children.next()` say so):

```java
Optional<Customer> customer = customers.findById("C1", Fetch.tree(50));
```

The mapping needs the profile's tree read: generated mappings bind it where the profile
grants it, and a hand-written one calls `withTree(Customer::key)`. Without it, a tree fetch
throws `UnsupportedOperationException` that names `withTree`, before anything is sent. The
read of a missing root is empty, as for `findById(id)`; the version of the root is the version
the tree was read at.

!!! agent "Ask your agent"
    ```text
    In our Spring Boot service, remove the @Import of the generated BankRepositories (the
    mappings register from oliviadb.client.db-class now) and read a customer with its accounts
    in one call with customers.findById(id, Fetch.tree(50)); say which child collections of the
    result were cut.
    ```

### Testing with `@ServiceConnection`

With `com.olivia-db:oliviadb-testcontainers` and
`org.springframework.boot:spring-boot-testcontainers`, annotating an
`OliviaDbContainer` with `@ServiceConnection` registers
`OliviaDbConnectionDetails` automatically (native address, HTTPS URL, CA
certificate, and the default principal's API key). `OliviaDbFixtures.loadNdjson`
loads NDJSON seed operations through `POST /v1/txn` (a batch of several roots that `txn scope aggregate` refuses is sent again per root), and
`OliviaDbContainer.freshTenant(principal)` mints an isolated tenant bearer JWT
without restarting the container.

To make the beans of a `@SpringBootTest` themselves use a fresh tenant, give the container
`withFreshTenantConnection(principal)`: the connection details then carry that tenant's bearer
token instead of the default key, and `db.connectionTenant()` is the same tenant for seeding it.

### The slice test `@DataOliviaDbTest`

`@DataOliviaDbTest` (`com.oliviadb.data.test`, in `spring-data-oliviadb`; the test dependencies
`spring-boot-test`, `spring-boot-test-autoconfigure` and `spring-test` are optional there, add them
to the application's test scope) loads the data layer only, as `@DataJpaTest` does for JPA:

```java
@DataOliviaDbTest
class LedgerRepositoryTests {
    @Container @ServiceConnection
    static OliviaDbContainer db = new OliviaDbContainer("ghcr.io/oliviadb/oliviadb:0.6.5");

    @Autowired CustomerRepository customers;
    @Autowired AggregateTemplate<?> template;
    ...
}
```

With `oliviadb.model.schema` the slice also has the model's `EntityDb`, its transaction manager and the
application's `@Component` classes that extend `com.oliviadb.client.model.Repository`.

The application's `@SpringBootConfiguration` is found and its `@EnableAggregateRepositories`
registers the repositories. The auto-configuration is limited to the aggregate client (client,
Jackson module, exception translation, transaction manager) and the generated mappings of
`oliviadb.client.db-class`; the DL/I store's is not part of it. The `@Component` classes of the scan
(services, controllers) are left out; `includeFilters` / `excludeFilters` change that, and
`useDefaultFilters = false` keeps them all. The list of auto-configurations is
`META-INF/spring/com.oliviadb.data.test.AutoConfigureDataOliviaDb.imports`, also usable alone as
`@AutoConfigureDataOliviaDb`. The slice starts with Spring Boot Actuator on the class path too (the
readiness group's addition of the client's health indicator is then simply left as it is).

As with the Spring Boot slices, the application's own `@Configuration` classes are not scanned: a
hand-written `AggregateMapping` bean, and a `@Repository` class that extends
`AggregateTemplateRepository`, are part of the slice only when the test names them with `@Import`
(otherwise a repository fails with "no AggregateMapping bean for ..."). The mappings generated for
`oliviadb.client.db-class` are always there.

The test does **not** roll back: a transaction of the aggregate transaction manager sends its
operations when it commits, so a rollback would only mean "never sent" and a repository would read
back nothing. Give each test its own tenant (`OliviaDbContainer.freshTenant`) or its own keys.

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
