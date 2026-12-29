<!-- SPDX-License-Identifier: Apache-2.0 -->
# OliviaDB Spring Boot starter

Use a native connection as a Spring bean without wiring it by hand. The starter
also provides a typed aggregate template and transaction manager. See the
[Spring guide](https://docs.olivia-db.com/spring/) for repositories and DL/I.

## Install

Add `com.olivia-db:oliviadb-spring-boot-starter:0.7.1` to your Maven dependencies.
The module is tested with Spring Boot 4.2.0. For Spring Boot 3.5 use `com.olivia-db:oliviadb-spring-boot3-starter`
(the same sources and packages; [Spring Boot versions](../../docs/spring-boot-versions.md)).

## Start with the native client

On a server with a TLS native listener, set `OLIVIADB_NATIVE_ADDR` to its
`host:port`, provision a restricted key in `OLIVIADB_API_KEY`, and point
`OLIVIADB_CA_FILE` at its CA (omit the property when the JVM already trusts it).

```yaml
oliviadb:
  client:
    native-address: ${OLIVIADB_NATIVE_ADDR}
    api-key: ${OLIVIADB_API_KEY}
    ca-file: ${OLIVIADB_CA_FILE}
```

Inject `com.oliviadb.client.NativeTransport` (the reconnecting `NativePool`)
or use the `com.oliviadb.client.dsl.Db` bean as the typed client. The
[starter context test](src/test/java/com/oliviadb/spring/StarterContextTest.java)
loads the application under these settings and asserts the native client, typed
client and aggregate transaction manager are registered.

> **Ask your agent:** Configure this starter with our trusted CA and native
> listener. Test that the application context loads with the intended transaction
> manager and does not fall back to HTTP.

## Transactions

Use `@Transactional("aggregateTransactionManager")` for template writes.
`REQUIRES_NEW` has an independent outcome and resumes the outer transaction.
A participating `REQUIRED` scope can mark the whole transaction rollback-only.
Reads are outside the transaction (no read-your-writes, no snapshot), and a refusal
of the server is the same Spring exception at the commit and in a repository (403
`PermissionDeniedDataAccessException`, 429 and 503 `TransientDataAccessResourceException`, a
failed `check` `ConditionFailedException`). See [typed aggregates in
Spring](../../docs/spring-aggregates.md) for propagation, read visibility and the table of
exceptions.

## Schema check

`oliviadb.client.schema-check` compares the schema the `db-class` was generated from with the
server's at startup: `warn` (the default) logs a difference, and logs that the check was not done
when the server does not answer, without stopping the start; `fail` stops the start on a
difference and also when the check cannot run (no answer, no connection to ask, a `db-class`
without `SCHEMA` and `VERSION`); `off` skips it. With `url` it reads the catalog; with only
`native-address` it asks the server's layout registry for every layout the code lists, which finds
code generated from a schema that is not deployed (set `url` too to compare versions). The
generated `*NativeDb` and `*HttpDb` classes carry the constants like `*Db`.

## Repositories

For interface-based CRUD, cursor paging and indexed query methods, add
`spring-data-oliviadb` and follow the [aggregate Spring Data guide](../../docs/spring-aggregates.md#spring-data-repositories).
The starter's class-based repository and typed template still work without
Spring Data.

## Switches and limits

Use `oliviadb.client.url` for the HTTP client, including agent state and memory.
If both URL and native address are configured, the typed client uses the native
pool. By default startup connects and authenticates. Set
`oliviadb.client.connect-on-start=false` to start without the server.
With Actuator probes enabled, `oliviaDbClient` is included in readiness,
not liveness, unless you configure readiness membership explicitly.
`oliviadb.client.retry-for` (default `15s`) is how long a request that was not done is tried again, and
`oliviadb.client.timeout` (default `30s`) how long one request may take, on the HTTPS client and the
native pool. Blank client properties count as unset. HTTP health requires both server
readiness and an authenticated catalog response.
Remove both addresses to turn off network client auto-configuration;
`oliviadb.data-dir` enables the separate embedded DL/I configuration.
