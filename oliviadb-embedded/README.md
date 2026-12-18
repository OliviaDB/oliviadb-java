<!-- SPDX-License-Identifier: Apache-2.0 -->
# oliviadb-embedded

The OliviaDB aggregate engine in the JVM, as H2 or SQLite are for relational code: for tests and tools,
one store per `Embedded.open`, one tenant per `freshTenant`, no socket, no container, no server process.
No TLS, no high availability, never a network listener.

```java
try (Embedded store = Embedded.open(Files.readString(Path.of("ledger.olv")))) {
    EmbeddedClient client = store.freshTenant("svc"); // a tenant no other client sees
    client.loadNdjson(Files.readString(Path.of("seed.ndjson")));
    Db db = new Db(client);                           // generated typed code runs unchanged
}
```

* A refusal is the `OliviaDbException` the HTTP client throws (status, problem document). A failure of
  the library itself (not found, another C ABI version, a refused schema, a closed store) is an
  `EmbeddedException`.
* The jar carries `liboliviadb_embedded_jni` for Linux and macOS, x86_64 and aarch64 (`/native/<os>-<arch>/`).
  `-Doliviadb.embedded.lib=FILE` or `OLIVIADB_EMBEDDED_LIB=FILE` loads another file.
* Not available: the change stream (`watch`); use `OliviaDbServer` (`oliviadb-testcontainers`) for it.
* Tests: `EmbeddedTest` skips when the library is absent, and fails when `OLIVIADB_REQUIRE_EMBEDDED=1`
  (CI sets it).

The core repository's `docs/embedded-aggregates.md` is the reference page (C ABI, all languages).
