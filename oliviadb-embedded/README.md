<!-- SPDX-License-Identifier: Apache-2.0 -->
# oliviadb-embedded

OliviaDB in the JVM, as H2 or SQLite are for relational code: a database on disk that stays, or a temporary
one for tests. No socket, no container, no server process, never a network listener.

A database on disk. The directory is the data directory of `oliviadb-server`, and a commit is on disk when
the call returns:

```java
import com.oliviadb.embedded.Embedded;
import com.oliviadb.embedded.EmbeddedClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

String schema = Files.readString(Path.of("ledger.olv"));
try (Embedded db = Embedded.openAt(Path.of("ledger.db"), schema)) { // create it, or open it
    EmbeddedClient client = db.client("acme", "svc"); // tenant, principal
    client.request("POST", "/v1/aggregates/Account/A1", Map.of("fields", Map.of("balance", "10.50")));
}
```

`Embedded.Mode` narrows what the call may do (`CREATE`, `OPEN`); `db.admin()` erases data subjects, backs up
and releases history. One database serves any number of threads and no monitor is held during a call; a call is
native code, so it keeps a virtual thread on its carrier until it returns. The JVM does not `fork`, and a
second process or a second open of the directory is refused.

A temporary database for tests:

```java
import com.oliviadb.client.dsl.Db;
import com.oliviadb.embedded.Embedded;
import com.oliviadb.embedded.EmbeddedClient;
import java.nio.file.Files;
import java.nio.file.Path;

try (Embedded store = Embedded.open(Files.readString(Path.of("ledger.olv")))) {
    EmbeddedClient client = store.freshTenant("svc"); // a tenant no other client sees
    client.loadNdjson(Files.readString(Path.of("seed.ndjson")));
    Db db = new Db(client);                           // the generated paths and models run unchanged
}
```

* A refusal is the `OliviaDbException` the HTTP client throws (status, problem document). A failure of
  the library itself (not found, another C ABI version, a refused schema or directory, a closed
  database) is an `EmbeddedException`.
* The jar carries `liboliviadb_embedded_jni` for Linux and macOS, x86_64 and aarch64 (`/native/<os>-<arch>/`).
  `-Doliviadb.embedded.lib=FILE` or `OLIVIADB_EMBEDDED_LIB=FILE` loads another file.
* There are no event streams (`watch`): ask `GET /v1/changes` for a batch, or use a server.
* From 0.6.4 on, generated `<Schema>Db` classes accept any `JsonTransport` (such as `EmbeddedClient`), so
  `new LedgerDb(client)` works directly. For code generated before 0.6.4, build the base `new Db(client)`
  (the generated paths and models run unchanged).
* Tests: `EmbeddedTest` and `DiskTest` skip when the library is absent, and fail when `OLIVIADB_REQUIRE_EMBEDDED=1`
  (CI sets it).

The core repository's `docs/embedded-database.md` is the reference page (guarantees, limits, all languages).
