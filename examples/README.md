<!-- SPDX-License-Identifier: Apache-2.0 -->
# Java examples

[Native shelf](src/test/java/com/oliviadb/examples/NativeShelfTest.java) writes a
shelf, reads it back and deletes it on the same connection. Run it against the SDK
test server with the `Shelf` aggregate:

```sh
mvn -pl examples -am test
```

Set `OLIVIADB_NATIVE_ADDR` and `OLIVIADB_API_KEY` with read and write grants for
the shelf. For TLS set `OLIVIADB_NATIVE_TLS=1` and, for a test CA,
`OLIVIADB_CA_FILE`. The repository's `check.sh` runs the example in CI.

> **Ask your agent:** Use the native shelf test as a starting point for our
> schema. Keep the connection scoped with try-with-resources.
