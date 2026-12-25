<!-- SPDX-License-Identifier: Apache-2.0 -->
# OliviaDB for Flyway

`com.olivia-db:oliviadb-flyway` runs OliviaDB schema deploys and data backfills as
[Flyway](https://documentation.red-gate.com/fd) Java migrations (Flyway Community Edition,
`flyway-core` 11.20.3, Apache-2.0; Java 17+). It is the smallest useful form: two migration
classes, no Flyway database plugin.

## What you get, and what you do not

* **`DeploySchemaMigration`**: validates a `.olv` schema, plans it against the schema the previous
  deploy recorded (`oliviadb schema plan`), **refuses breaking changes** unless the migration says
  `allowBreaking`, deploys it (through a `SchemaDeployer`, such as the `CliSchemaDeployer` of
  `oliviadb-liquibase`) and records the new baseline.
* **`BackfillMigration`**: the guarded, resumable field copy of `oliviadb migrate` (each node is
  checked and updated in one transaction; a concurrent write is never overwritten; a stopped run
  continues from its checkpoint; a step edited after it ran is refused).
* **Flyway's history lives in a JDBC database.** OliviaDB has no JDBC driver, so Flyway needs a
  database for its `flyway_schema_history` table: the application's relational one, or a small one
  kept for this (H2, SQLite). The schema baseline is kept in OliviaDB agent state
  (`["flyway","schema"]`, key `current`) and the backfill checkpoints in `["migrations"]`, as the
  Liquibase extension and `oliviadb migrate` do. If you want the history itself in OliviaDB, use
  the [Liquibase extension](../oliviadb-liquibase/README.md).
* Not built: SQL migrations (OliviaDB takes no SQL DDL), undo migrations (a deployed schema is
  not undone: write a new version), a Flyway `DatabaseType` for OliviaDB.

## Use

```xml
<dependency>
  <groupId>com.olivia-db</groupId>
  <artifactId>oliviadb-flyway</artifactId>
  <version>0.7.0</version>
</dependency>
<dependency>
  <groupId>org.flywaydb</groupId>
  <artifactId>flyway-core</artifactId>
  <version>11.20.3</version>
</dependency>
```

```java
OliviaDbClient client = OliviaDbClient.builder(URI.create("https://localhost:8443"))
    .apiKey(System.getenv("OLIVIADB_KEY")).build();
SchemaDeployer deployer = CliSchemaDeployer.builder()
    .schemaFile(Path.of("/srv/oliviadb/bank.olv")).build();   // the file the server loads
OliviaDbMigrations olivia = new OliviaDbMigrations(client, deployer);

Flyway.configure()
    .dataSource("jdbc:h2:./flyway-history", "sa", "")
    .locations("classpath:no-such-location")                  // no SQL migrations
    .javaMigrations(
        DeploySchemaMigration.fromResource("1", "bank schema", olivia, "/schemas/bank-v1.olv"),
        DeploySchemaMigration.fromResource("2", "add phone", olivia, "/schemas/bank-v2.olv"),
        new BackfillMigration("3", "copy name", olivia, "copy-name", "Customer", "name", "full_name", false))
    .load()
    .migrate();
```

**Restart between a schema change and its backfill.** The running server keeps the old schema until it is
restarted on the file the deploy wrote; no call replaces the schema of a running server. With all three
migrations in one `migrate()` as above, the backfill into a new field fails (`no field ... (deploy the schema
that adds it first ...)`), and Flyway then needs `repair` before it runs again. Run the deploys first
(`.target("2")`), restart the server, then `migrate()` without the target, or restart it from the deployer's
`afterDeploy` hook.

Migrations are given as values (version, description, content), not found by class name, so
a schema or a backfill edited after it ran fails `validate` by its checksum, as an edited SQL
migration does. A migration that fails (a breaking plan, a refused backfill) stops `migrate`;
nothing of the refused schema is recorded. Allowing a breaking change is a different, reviewed
migration: `schema.allowingBreaking(version, description)`.

The key needs the `read` and `write` scopes (agent state) plus the grants the backfills use. See
[schema evolution](https://docs.olivia-db.com/latest/schema-language/) and [data
migrations](https://docs.olivia-db.com/latest/migrations/) for what a breaking change is and how a backfill
is guarded.

Tests: `OliviaDbFlywayTest` runs real Flyway on an in-memory H2 history with a deployer that
follows the `SchemaDeployer` contract: version order, run once, a refused breaking change
leaves the baseline, a changed schema fails `validate`.

!!! agent "Ask your agent"
    ```text
    Using the oliviadb-develop skill, add the Flyway migrations of this project: one
    DeploySchemaMigration per version of schema/app.olv in src/main/resources/schemas, in order,
    and a BackfillMigration for the field that moved. Run the tests, and say which change the
    plan reported as breaking and why you did not allow it.
    ```
