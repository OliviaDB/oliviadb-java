<!-- SPDX-License-Identifier: Apache-2.0 -->
# OliviaDB Spring Boot starter

Use a native connection as a Spring bean without wiring it by hand. The starter
also provides a typed aggregate template and transaction manager. See the
[Spring guide](https://docs.olivia-db.com/spring/) for repositories and DL/I.

## Install

Add `com.olivia-db:oliviadb-spring-boot-starter:0.4.0` to your Maven dependencies.
The module is tested with Spring Boot 4.2.0.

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

Inject `com.oliviadb.client.NativeClient` in a `@SpringBootApplication` or use
the `com.oliviadb.client.dsl.Db` bean as the typed client. The
[starter context test](src/test/java/com/oliviadb/spring/StarterContextTest.java)
loads the application under these settings and asserts the native client, typed
client and aggregate transaction manager are registered.

> **Ask your agent:** Configure this starter with our trusted CA and native
> listener. Test that the application context loads with the intended transaction
> manager and does not fall back to HTTP.

## Switches and limits

Use `oliviadb.client.url` for the HTTP client, including agent state and memory.
If both URL and native address are configured, the typed client uses the native
connection. Remove both settings to turn off network client auto-configuration;
`oliviadb.data-dir` enables the separate embedded DL/I configuration.
