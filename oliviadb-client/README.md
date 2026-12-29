<!-- SPDX-License-Identifier: Apache-2.0 -->
# oliviadb-client

The Java client of [OliviaDB](https://olivia-db.com/), the next-generation database for the agentic
enterprise, where business applications and AI agents operate on the same transactional data. Your own
classes are business records, saved and read as a whole, changed in ACID transactions, queried, with history
and change streams; the same server keeps memory and state for AI agents. The native protocol is
`NativeClient` (one connection, many requests from several threads). Failover to the primary of a
high-availability pair. Java 17 or later.

## Your classes as the model

[Ten minutes to a first object](https://docs.olivia-db.com/latest/sdk2/java/start/) is the guide.

`com.oliviadb.client.model` reads and writes the application's own records and classes, with tracked saves and
transactions that depend on what they read: see [the model](https://docs.olivia-db.com/latest/sdk2/java/model/),
[repositories](https://docs.olivia-db.com/latest/sdk2/java/repositories/), [transactions](https://docs.olivia-db.com/latest/sdk2/java/transactions/) and [errors](https://docs.olivia-db.com/latest/sdk2/java/errors/).

## Install

```xml
<dependency>
  <groupId>com.olivia-db</groupId>
  <artifactId>oliviadb-client</artifactId>
  <version>0.7.1</version>
</dependency>
```

If your application uses the Java module path, put the client and its dependencies on the
module path and declare `requires com.oliviadb.client;` in your `module-info.java`. The jar has
an explicit module descriptor: it exports `com.oliviadb.client` and `com.oliviadb.client.dsl`
(`internal` stays private), `requires transitive com.fasterxml.jackson.databind` (its API uses
`JsonNode`) and `java.net.http`, and `jlink` can build an image from it. The other jars of this
repository (the Spring Boot starter, Spring Data, the DL/I binding and mapping, the adapters) are
automatic modules with a name of their own: `com.oliviadb.spring`, `com.oliviadb.data`,
`com.oliviadb.dli`, `com.oliviadb.dli.mapping`, `com.oliviadb.langchain4j`,
`com.oliviadb.springai`. Generated typed code in your own module reads the client, so the
module that holds it needs `requires com.oliviadb.client;`.

## Example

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

## Listing and watching

A typed listing's `send()` reads one page. To read more, use `all()` in a for-each loop
or use the lazy stream:

```java
try (var accounts = db.list(customer.accounts()).limit(50).stream()) {
    accounts.limit(100).forEach(System.out::println);
}
```

`limit(50)` sets the page size, not the total number of models. Further pages follow
the cursor at the first page's version, using `as_of`; a profile that does not say
`as_of allowed` answers 403 for it, and the walk then goes on without it and reads live
pages, not one snapshot (`count()`, `sum`, `min`, `max` and `db.next(page)` do the same).
`pages()` never uses `as_of`.

To read one page at a time yourself, `db.next(page)` is the page after `page`: the same listing after its
`next`, at the first page's version (an `Optional`, empty after the last page):

```java
var page = db.list(customer.accounts()).limit(50).send();
while (true) {
    page.nodes().forEach(System.out::println);
    var more = db.next(page);
    if (more.isEmpty()) break;
    page = more.get();
}
```

> **Ask your agent:** "Replace my `afterNext(page.next())` loops with `db.next(page)` where the profile allows `as_of`."

A page's continuation can also be kept as a value: `page.cursor()` is an `Optional<Cursor>` (empty after the
last page) and `db.list(c).after(cursor)` reads the page after it. `from(parts)` starts a listing at a key
(included) and `descending()` lists in reverse key order, so the last postings of an account are
`db.list(account.postings()).descending().limit(20).send()` (the server must offer `list.desc`; an older server
refuses the request and the refusal is thrown). `where(w)` refuses a filter that belongs to another type with an
`IllegalArgumentException` before any request; `db.list(c, w -> ...)` is checked by the compiler.

An open native change stream is also an `Iterable`. To use stream operators instead,
call `asStream()` on the open watch and close the returned stream to cancel the watch.
It consumes the same cursor as iteration; it does not open a second watch.

## Model nullability

Generated packages are JSpecify `@NullMarked`. The client brings in `org.jspecify:jspecify`
on the compile classpath; on the module path put that module there too and add
`requires org.jspecify;` to the module holding your generated code. No codegen switch
or runtime option is needed.

An optional read component is `@Nullable`: for example, check a retail case's
`birthDate()` for null when its profile can omit it. A profile that hides a component
entirely has no such accessor. A masked value that is shown is a string. A detached
model has a null `path()`; `node()` requires a server path. A reference whose value
is explicitly “none” remains a non-null `Ref` with `isNone() == true`; a missing
optional reference is null. A required field absent from an older writer layout is
filled according to the schema's evolution rules, not treated as optional.

## Asynchronous requests

Use the same typed requests over HTTP or native, ending with `sendAsync()`:

```java
CompletableFuture<Page<Account>> pending = db.list(Customer.key("C1").accounts())
    .limit(10).sendAsync();
```

The HTTP client uses `HttpClient.sendAsync`; native replies share the connection's reader.
Callbacks do not run on the native reader. Use `thenApplyAsync(fn, executor)` for work
you want on a particular executor. Request options are copied when you submit them.
For a raw HTTP route, use `OliviaDbClient.requestAsync(method, path, body)`.

Use `db.txnAsync(t -> ...)` or `db.txnValueAsync(t -> ...)` to commit a transaction.
The collection function runs on a worker; synchronous reads inside it block that worker.
The overload `txnValueAsync(f, retries)` sets the same retry budget as `txnValue`.
Transport loss after a write may have reached the server fails with
`OutcomeUnknownException` and is never retried. Call `cancel(true)` or apply
`orTimeout` to the SDK's returned future (not a dependent stage) to stop waiting and
attempt to cancel the exchange. Cancellation is not rollback: read to verify a write
before submitting it again. The client timeout still applies unless disabled.

## Flow change feeds

Use a native watch for live delivery (also works over a `NativePool`):

```java
Flow.Publisher<Change<CustomerChange>> changes = nativeDb.watch(Customer.any())
    .from(position).publisher();
```

Each subscriber opens its own watch and receives no more than it requests. A native
watch buffers up to 256 change frames by default; `publisher(capacity)` sets the
per-subscriber bound. If a subscriber falls behind, the client cancels that stream
and calls `onError` with `503 change buffer full (N frames)`; other streams continue. The native wire protocol has no per-watch
credits. Save the last processed position if you need to resume; the pool does not
automatically replay a terminated subscription. Cancelling a subscription sends a
native CANCEL and does not signal completion.

With `httpDb.watch(...).from(position).publisher()`, the client catches up using
HTTP batches and completes on the first empty batch. It does not tail or poll while
idle. `limit(n)` controls the maximum batch size (default 100, from 1 to 1000); each
actual request also respects current demand.

A wildcard below the root is a pattern of the generated code
(`Customer.any().accounts().any().postings()`): it implements `CanWatch` only, so `get`, `update`
and `delete` do not compile with it.

## Typed requests

`db.get(path).each(5)` requests a tree with up to five children of each kind.
A listing's `limit(n)` must be between 1 and 1000 and not exceed the profile's grant.
For request metrics or tracing, use `addObserver` and `removeObserver`; `observe`
still sets a separate, replaceable observer. Observers must not throw.

`AsyncV2Db` is the handle of `--api 2` code for asynchronous code: the methods of `V2Db` under
the same names, each result a `CompletableFuture`; `all(listing)` gives an item at a time, and
`changes(..).publisher()` the change stream.

```java
var db = new AsyncV2Db(new V2Db(client));          // or (handle, executor)
db.get(Account::fromWire, customer, account)
  .thenCompose(a -> db.update(patch, Keys.of(customer, account), guards));
```

A cancelled or timed-out future sends no further request: `insertMany` stops after the
transaction in flight and `runTxn` does not run again. A write already sent has an **unknown
outcome**: it may be committed. Under an idempotency key `txnResult(key)` says whether it is,
and the same call again cannot write it twice.

A result of a version 2 write and a change record say what happened in one set of words
(`com.oliviadb.client.model.Outcome`): `result.outcome()`, `change.outcome()`.

A result and a change record give the node's key as the generated key record, so no code takes a
path apart: `int step = t.lastStep()` after a step of the transaction, then
`written.results().get(step).nodeKey(Note.Key.TYPE, Note.Key::fromWire)`, also for a key the server
assigned and for a twin's identity; `change.nodeKey(..)` takes the same arguments.

## Typed transactions

An empty transaction returns a `Written` with no results and version zero without
contacting the server. Use `txnValue(f, retries)` to change the number of retries
after a failed unchanged precondition (zero disables them). Before the k-th retry the call waits a random
time of 1 ms to min(20 * 2^(k-1), 200) ms. A patch cannot both set and add to the same field.

`Db.txn(Consumer<Txn>)` collects operations and sends them as one transaction (it runs the
function again after a 412). `txnValue` takes a function that returns something, and gives it back
with the answer, so nothing has to leave the function through a captured array:

```java
Written.Done<String> done = db.txnValue(t -> {
    String key = "seq-" + (t.get(Account.key("A-1")).model().nextSeq() + 1);
    t.insert(Account.key("A-1").entries(), new Entry.New(key, ...));
    return key;
});
String chosen = done.value();                              // the last run's value
String path = done.written().results().get(0).path();      // "Account/A-1/Entry/seq-7"
String ordinal = done.written().results().get(0).ordinal(); // a twin's ordinal, else null
```

`Written.results()` has the operation and path the server gave each operation, in the order they
were collected (`TypedRequestsTest` runs this against a stub of `POST /v1/txn`).

With generated code, use `t.check(path, where -> where.status(AccountStatus.OPEN))` for a
field precondition. Unlike a version check, it needs no read and a failure is returned to the
caller without rerunning the callback. The generated predicates cover only fields the profile
can read unmasked. Numbers, strings, dates and timestamps also support ordered comparisons.
`timestamp` fields store UTC microseconds: `com.oliviadb.client.dsl` and `com.oliviadb.client.model`
refuse an `Instant` with sub-microsecond nanoseconds (such as `Clock.instant()` on JDK 17+) with
`IllegalArgumentException` when encoding before sending (naming the field in `model`), so truncate
with `instant.truncatedTo(ChronoUnit.MICROS)`; `com.oliviadb.client.v2.Codecs.TIMESTAMP` formats to
six fractional digits for 0.7 compatibility.

For a generated numeric add result, call
`t.updateAs(path, patch -> patch.addNextSeq(1), Account.Added.NEXT_SEQ)`. The returned
`Bound<Long>` can supply a later insert's single numeric key via
`t.insert(path.entries(), seq, new Entry.NewFields("posted"))`; the generated `NewFields`
contains just the non-key fields. Return `seq` from `txnValue` and call `done.value().value()`
after commit to read the allocated number. The bound key placeholder itself works only
in the transaction that allocated it.

A write whose answer is too large for one frame of the native protocol still commits: the server
answers with `results_omitted`, and `Written.resultsOmitted()` is true. `results()` then throws
`IllegalStateException` (an empty list would hide that the write was applied); the write is not
sent again, and the data is read back with `get` to see what it did.

## Errors

Every failure is an `OliviaDbException`; its subtype says what to do, so code need not compare
`status()` numbers (the examples below are run by `ProblemTest`):

| Subtype | Status | Meaning | Sending it again |
| --- | --- | --- | --- |
| `NotFoundException` | 404 | the node, index or route does not exist | no |
| `ConflictException` | 409 | a version conflict, or a unique index that has the key: `index()`, `existing()` | after reading |
| `PreconditionFailedException` | 412 | an `expected_version` or `check` did not hold | after reading |
| `AuthenticationException` | 401 | the credential does not authenticate | no |
| `ForbiddenException` | 403 | the access profile refuses: `grant()`, `limit()`, `scope()`, `records()` | no |
| `InvalidRequestException` | 400, 422 | the request is wrong: `field()`, `target()` | no |
| `UnavailableException` | 503 | **not applied**: not ready, or no connection could be made | yes |
| `OutcomeUnknownException` | 504 | a write that may have been applied | **read first** |

```java
try {
    db.insert(Entry.of(account, 5), entry);
} catch (OliviaDbException.ConflictException e) {
    // a unique index named in e.index() already has this key, on e.existing()
    String where = e.existing().orElseThrow();
}
```

The extra members of the problem document are read by `index()`, `existing()`, `grant()`,
`limit()`, `field()`, `target()`, `scope()` and `records()` (each is empty when the problem has none).
A transaction that writes across the profile's `txn scope` is a `ForbiddenException` with `scope()`
(`aggregate`, `cross` or `agent`) and `records()` (the paths it crossed with): the signal to switch
to a saga or to a profile with `txn scope cross`, which needs no parsing of `detail()`. Over a bound
of records the server answers 413 with `scope()` and `limit()`. `problem()` is the whole document.

### Where the refusal came from

(This section, the descending listing, the start of a change stream and `busyRetry` run on a live server in
`ReadmeExamplesLiveTest`.)

`OliviaDbException.opIndex()` (an `OptionalInt`) is the place of the refused operation in the transaction and
`reason()` (an `Optional<String>`) the server's stable word for why (`exists`, `unique-index`, `referenced`,
`changed`, ...). A failed chunk of `insertMany` marks the node the server named as the cause:
`InsertedMany.Item.cause()` is true for it and `InsertedMany.causes()` lists the positions of those nodes in the
nodes given; the other nodes of the chunk failed with it.

## Timeouts, failures and retries

`timeout(Duration)` of the builder (30 s by default) bounds each request. A request that fails
before it was sent (connection refused, TLS handshake) was not applied: the client tries the next
node (several nodes) and, when none takes it, throws `UnavailableException` (503, `retryable()`).
A request that fails **after** it was sent (a timeout, a connection reset) may have been applied:

* a read (`GET`, the `POST` routes that only read) and `remember` with a `step_id` (the server
  replays the first answer) are sent to the next node;
* any other write without an idempotency key (`PATCH`, `POST /v1/txn`, an insert, `state_put` ...) is
  **never** sent again;
  the call throws `OutcomeUnknownException` (504) with the transport failure as its cause.
  Read the data to find out whether it was applied before you write again.

```java
try {
    db.request("PATCH", "/v1/aggregates/Account/A-1", Map.of("add", Map.of("balance", "100.00")));
} catch (OliviaDbException.OutcomeUnknownException e) {
    // do not repeat the PATCH: read the account, see whether the balance moved
}
```

(`HttpRetryTest` runs this against stub nodes.) A write of aggregates under an idempotency key
(`db.idempotent("key")`; the profile must say `idempotency keep <duration>`) is sent again under that
key, and the server answers a repeat with the stored result instead of writing twice.

### The native client

`NativeClient` ends a request that gets no answer after `timeout(Duration)` (30 s by default,
`null` for none) and a call can set its own: `client.withTimeout(Duration.ofSeconds(2), () ->
client.get(path, params))`. The failure is `OutcomeUnknownException` for a request that can change
data (the same for a connection that ends while it waits) and `UnavailableException` for a read.
A request on a connection that had already ended never left, so it is an `UnavailableException`
too. A route that fails throws `OliviaDbException`; an `Ack` is always a success, `ack.status` is
2xx. (`NativeFailuresTest`.)

## Change streams

`watch(..).stream()` of the generated `HttpDb` and `NativeDb` (and `V2Db.changes(..).stream()`) is one stream, the
same over both transports. It returns once the server has fixed its start, so a write made after it is on the
stream. The reader's pace is the flow control: at most `buffer(n)` changes (default 256) are held, a slow reader
slows the stream and nothing is dropped. `position()` is where to open it again with `from(..)`. The stream resumes
by itself after the server's `stream-paused`, a lost connection (over a pool) and a busy or stopping server;
`PositionExpiredException` says the changes after the position are gone (read the data again, then open from
`now`). `close()` ends it, also while another thread waits in `hasNext()`.

```java
try (var changes = db.watch(Customer.any().accounts()).from(stored).stream()) {
    for (var change : changes) {
        publish(change);
        store(changes.position().orElseThrow());
    }
}
```

Over HTTP it is a paged pull of `GET /v1/changes` (`poll(..)`, 500 ms, is the wait after an empty answer); the
server holds nothing for it. The typed `publisher()` is the same stream for a `Flow.Subscriber` (over HTTP the
generated `HttpDb.watch(..).publisher()` is a catch-up that completes at the first empty batch, and asks a failed
batch again). `NativeClient.changes`, `NativeClient.changesPublisher` and `OliviaDbClient.changeStream` are the raw
streams, not resumed: a lost connection makes their
`hasNext()` throw a retryable `UnavailableException`, and the stream is opened again after the last position. A server older than 0.6 does no credit: a native stream then keeps at most 65,536 frames
and fails with `change-buffer-full`. `startPosition()` and `startConfirmed()` say what the server fixed (empty
over the native protocol against a server older than 0.6).

## A token that expires

An access token is valid for minutes. Give the function that gets one instead of the token:

```java
Supplier<String> tokens = () -> identityProvider.accessToken();
OliviaDbClient http = OliviaDbClient.builder(uri).tokenSupplier(tokens).build();
NativePool pool = NativePool.tls(List.of("db.example.com:7655"), tls, "bearer", tokens, 4);
```

The token is kept, and the function is asked again when a fifth of its lifetime (30 s at most) is left before
the JWT's `exp`, and after a 401; threads that wait share one call. The server answers 401 before it does any
work, so the refused request is sent once more with the new token, a write too. The pool opens new connections
before `exp` and leaves the old ones to the requests on them. `NativeClient.connectTls` with a function asks once:
one connection holds one token. A change stream the SDK resumes is resumed after a 401 too, once; a raw stream
(`changeStream`, `changes`, `events`) ends with the 401.

## Busy servers

`NativeClient` reads (`get`, `lookup`, `search`, `count`, `batchGet`) are sent again for up to 10 s while the
server answers 503 `busy` (not carried out), pausing 50 ms growing to 1 s; `Db.txn`, `txnValue` and
`txnValueAsync` do the same for a transaction. `NativeClient.busyRetry(Duration)` changes the time (`null` or
zero: not at all).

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

### Closing

One client per process, never closed, is the normal case. A test or tool that builds clients for
short-lived servers closes each one so that its `java.net.http.HttpClient` stops its selector
thread and drops its connections:

```java
try (OliviaDbClient db = OliviaDbClient.builder(uri).apiKey(key).caFile(pem).build()) {
    db.recall("Where does Ann work?", 300);
} // JDK 21+: HttpClient.shutdownNow(); JDK 17 to 20: only marks the client closed
```

A request on a closed client throws `IllegalStateException`. (`HttpClientSetupTest`.)

## Links

* Moving to 0.6 (what to change, the typed API): <https://docs.olivia-db.com/latest/upgrade-0.6/#client-libraries>, <https://docs.olivia-db.com/latest/migration-0.6/>
* Documentation: <https://docs.olivia-db.com/>
* Repository: <https://github.com/OliviaDB/oliviadb-java>
* Changelog of this module: <https://github.com/OliviaDB/oliviadb-java/blob/main/CHANGELOG.md>
* Release notes of the server: <https://github.com/OliviaDB/oliviadb/releases>

Licence: Apache-2.0.
