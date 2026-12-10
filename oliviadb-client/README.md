<!-- SPDX-License-Identifier: Apache-2.0 -->
# oliviadb-client

The Java client of [OliviaDB](https://olivia-db.com/)'s network API: agent memory (remember,
recall), agent state, paths, native aggregates, change streams, with failover to the primary
of a high-availability pair; and the native protocol (`NativeClient`: one connection, many
requests from several threads, rows decoded only when a field is read). Java 17 or later.

## Install

```xml
<dependency>
  <groupId>com.olivia-db</groupId>
  <artifactId>oliviadb-client</artifactId>
  <version>0.4.0</version>
</dependency>
```

## Example

A server from the core image (`docker run -d -p 8443:8443 -v oliviadb-data:/data
ghcr.io/oliviadb/oliviadb`), its API key in `OLIVIADB_API_KEY`, its certificate in a trust
store the JVM uses (`-Djavax.net.ssl.trustStore=...`), or given to the builder as the PEM file of
the server's certificate (`.caFile(Path.of("server.pem"))`, the same option as the native
client's `TlsOptions.caFile`) or as an `SSLContext` (`.sslContext(...)`):

```java
import com.oliviadb.client.Fact;
import com.oliviadb.client.OliviaDbClient;
import java.net.URI;
import java.util.List;

public class QuickStart {
    public static void main(String[] args) {
        OliviaDbClient db = OliviaDbClient.builder(URI.create("https://localhost:8443"))
                .apiKey(System.getenv("OLIVIADB_API_KEY"))
                .build();
        db.remember("t1", "Ann works at Acme.", "ann-1", List.of("Ann"), List.of(new Fact("Ann", "employer", "Acme")));
        System.out.println(db.recall("Where does Ann work?", 300).text());
    }
}
```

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

## Typed transactions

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

## Errors

Every failure is an `OliviaDbException`; its subtype says what to do, so code need not compare
`status()` numbers (the examples below are run by `ProblemTest`):

| Subtype | Status | Meaning | Sending it again |
| --- | --- | --- | --- |
| `NotFoundException` | 404 | the node, index or route does not exist | no |
| `ConflictException` | 409 | a version conflict, or a unique index that has the key: `index()`, `existing()` | after reading |
| `PreconditionFailedException` | 412 | an `expected_version` or `check` did not hold | after reading |
| `ForbiddenException` | 403 | the access profile refuses: `grant()`, `limit()` | no |
| `InvalidRequestException` | 400, 422 | the request is wrong: `field()`, `target()` | no |
| `UnavailableException` | 503 | **not applied**: not ready, or no connection could be made | yes |
| `OutcomeUnknownException` | 504 | a write that may have been applied | **read first** |

```java
try {
    db.insert(Entry.of(account, 5), entry).send();
} catch (OliviaDbException.ConflictException e) {
    // a unique index named in e.index() already has this key, on e.existing()
    String where = e.existing().orElseThrow();
}
```

The extra members of the problem document are read by `index()`, `existing()`, `grant()`,
`limit()`, `field()` and `target()` (each is empty when the problem has none); `problem()` is the
whole document.

## Timeouts, failures and retries

`timeout(Duration)` of the builder (30 s by default) bounds each request. A request that fails
before it was sent (connection refused, TLS handshake) was not applied: the client tries the next
node (several nodes) and, when none takes it, throws `UnavailableException` (503, `retryable()`).
A request that fails **after** it was sent (a timeout, a connection reset) may have been applied:

* a read (`GET`, the `POST` routes that only read) and `remember` with a `step_id` (the server
  replays the first answer) are sent to the next node;
* any other write (`PATCH`, `POST /v1/txn`, an insert, `state_put` ...) is **never** sent again;
  the call throws `OutcomeUnknownException` (504) with the transport failure as its cause.
  Read the data to find out whether it was applied before you write again.

```java
try {
    db.request("PATCH", "/v1/aggregates/Account/A-1", Map.of("add", Map.of("balance", "100.00")));
} catch (OliviaDbException.OutcomeUnknownException e) {
    // do not repeat the PATCH: read the account, see whether the balance moved
}
```

(`HttpRetryTest` runs this against stub nodes.) Only `remember` is idempotent on the server; the
`Idempotency-Key` header is honoured for that route alone, so the client does not treat any other
request as repeatable because of a key.

### The native client

`NativeClient` ends a request that gets no answer after `timeout(Duration)` (30 s by default,
`null` for none) and a call can set its own: `client.withTimeout(Duration.ofSeconds(2), () ->
client.get(path, params))`. The failure is `OutcomeUnknownException` for a request that can change
data (the same for a connection that ends while it waits) and `UnavailableException` for a read.
A request on a connection that had already ended never left, so it is an `UnavailableException`
too. A route that fails throws `OliviaDbException`; an `Ack` is always a success, `ack.status` is
2xx. (`NativeFailuresTest`.)

## Links

* Documentation: <https://docs.olivia-db.com/>
* Repository: <https://github.com/OliviaDB/oliviadb-java>

Licence: Apache-2.0.
