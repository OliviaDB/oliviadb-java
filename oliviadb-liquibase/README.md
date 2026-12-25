<!-- SPDX-License-Identifier: Apache-2.0 -->
# OliviaDB for Liquibase

`com.olivia-db:oliviadb-liquibase` is a Liquibase extension for versioning OliviaDB `.olv` schemas
and running guarded data backfills, with Liquibase's changelog lock and execution history stored
inside OliviaDB itself. Built against Liquibase 4.33.0 (Apache-2.0) and Java 17+.

## What it provides

* **Custom Liquibase database, connection, lock, history, and executor** discovered via Java's
  `ServiceLoader` (`META-INF/services/*`):
  * `OliviaDbDatabase` (`shortName = "oliviadb"`), `OliviaDbConnection` (`oliviadb:https://...`),
    `OliviaDbDriver` (`java.sql.Driver` bridge for Liquibase's `DatabaseFactory`),
  * `OliviaDbLockService` (atomic distributed lock in OliviaDB agent state),
  * `OliviaDbChangeLogHistoryService` (changeset history, checksums, and tags in OliviaDB agent state),
  * `OliviaDbExecutor` (routes OliviaDB statements without JDBC).
* **`deploySchema` change type** (`DeploySchemaChange`): validates an `.olv` file with
  `oliviadb schema check` (and optionally `oliviadb profile check`), plans it against the
  previously deployed schema with `oliviadb schema plan NEW --against OLD --json`, refuses
  incompatible (breaking) changes by default unless `allowBreaking="true"` is explicitly set,
  deploys it through a `SchemaDeployer`, and records the new baseline in OliviaDB.
* **`backfillField` change type** (`BackfillChange`): runs a guarded, resumable, decimal-aware
  field copy over `/v1/aggregates/...` and `/v1/txn`, equivalent to `oliviadb migrate`
  (`docs/migrations.md`). Every node copy executes a `check` on the old field and an `update` on
  the new field in one transaction, re-reading and retrying on HTTP 412 so concurrent writers are
  never overwritten.

## Why lock and history live in OliviaDB agent state

OliviaDB stores business data in **native aggregates** declared in a `.olv` schema and **agent
state** (`/v1/state/*`, namespaced JSON documents available on any server for keys with the `read` and `write` scopes). This extension keeps Liquibase metadata in agent-state namespaces rather than
a dedicated aggregate:

| Purpose | Namespace (default prefix `liquibase`) | Key | Notes |
|---|---|---|---|
| Changelog lock | `["liquibase", "lock"]` | `"changelog"` | Acquired atomically with `expected_version = 0` (`POST /v1/state/put`); deleted on release |
| Changelog history | `["liquibase", "changelog"]` | SHA-256 of `(changeLog, id, author)` | One JSON document per `RanChangeSet` (checksum, order, tag, contexts, labels, deployment id) |
| Deployed schema baseline | `["liquibase", "schema"]` | `"current"` | Last deployed `.olv` source, version, SHA-256, and `allowBreaking` flag used by `schema plan` |
| Backfill checkpoints | `["migrations"]` | `stepName` (default changeset `id`) | Same namespace and record format (`status`, `hash`, `cursor`, counts, `database_version`) as `oliviadb migrate` |

Choosing agent state over a dedicated Liquibase aggregate has three advantages:

1. **Zero schema coupling**: applications do not need to add Liquibase-internal aggregates or
   profile grants to their domain `.olv` schemas.
2. **Clean bootstrapping**: Liquibase can acquire its lock and record the initial `deploySchema`
   changeset before any application aggregate exists on the server.
3. **Atomic locking and parity with `oliviadb migrate`**: `/v1/state/put` supports MVCC
   `expected_version = 0` (create-only-if-absent) for mutual exclusion across concurrent runners,
   and `oliviadb migrate` already keeps its migration records in agent state (`["migrations"]`).

The default `liquibase` prefix can be overridden via the `namespace` URL parameter/property or
`Database.setLiquibaseSchemaName(...)` (for example `namespace=billing/liquibase`).

## Liquibase extension API references

Built strictly against Liquibase 4.x's public extension API (Liquibase 4.33.0, Apache-2.0):

* [Liquibase Extensions & Integrations Overview](https://contribute.liquibase.com/extensions-integrations/) —
  `ServiceLoader` discovery (`META-INF/services/`) and extension packaging.
* [Add a Database](https://contribute.liquibase.com/extensions-integrations/extension-guides/add-a-database/) —
  implementing `liquibase.database.Database` (`AbstractJdbcDatabase`), `DatabaseConnection`,
  `LockService`, `ChangeLogHistoryService`, and `Executor` with `PrioritizedService.PRIORITY_DATABASE`.
* [Add a Change Type](https://contribute.liquibase.com/extensions-integrations/extension-guides/add-a-change-type/) —
  implementing `liquibase.change.AbstractChange` with `@DatabaseChange` and
  `@DatabaseChangeProperty` under the standard extension XML namespace
  `http://www.liquibase.org/xml/ns/dbchangelog-ext` (also parsed natively in YAML and JSON changelogs).
* OliviaDB core documentation: `docs/schema-language.md` (schema evolution and `oliviadb schema plan`),
  `docs/migrations.md` (guarded backfills and `oliviadb migrate`), and `docs/operations.md`
  (`oliviadb schema apply`).

## Dependency

`liquibase-core` is declared `provided`, so bring the Liquibase runtime you use (CLI, Maven
plugin, Spring Boot, or embedded Java). The extension is compiled against 4.33.0, the oldest
version supported, and works with 4.33.0 and 5.0.5: `check.sh` runs `tools/liquibase-jar-test.sh`
(the built jar in Liquibase's own command line, against a live server) with both. The version to
bring is your choice; we recommend 5.0.5, for the advisory below:

```xml
<dependency>
  <groupId>com.olivia-db</groupId>
  <artifactId>oliviadb-liquibase</artifactId>
  <version>0.7.0</version>
</dependency>
<dependency>
  <groupId>org.liquibase</groupId>
  <artifactId>liquibase-core</artifactId>
  <version>5.0.5</version>
</dependency>
```

Advisory: Liquibase up to and including 5.0.4, the 4.x line too, is in the affected range
(`<= 5.0.4`, fixed in 5.0.5) of the published advisory
[GHSA-gwgq-2w5j-4vrf](https://github.com/liquibase/liquibase/security/advisories/GHSA-gwgq-2w5j-4vrf),
"Class instantiation from the value!{type} notation in changelog and snapshot files". It matters
when you run changelogs or snapshots that you did not write or review. It is fixed in 5.0.5.

Licence of each: Liquibase 4.x is under the Apache License 2.0. From 5.0 on, Liquibase states that
"Liquibase Community is licensed under the Functional Source License, Version 1.1, ALv2 Future
License (FSL-1.1-ALv2)" ([Liquibase](https://www.liquibase.com/blog/liquibase-community-for-the-future-fsl)).

## Connection URL and properties

When opening via Liquibase's `DatabaseFactory` (or CLI / Maven / Spring):

```text
oliviadb:https://localhost:8443?caFile=/path/to/oliviadb-ca.pem&schemaFile=/srv/oliviadb/bank.olv
```

| Property / query param | Environment fallback | Meaning |
|---|---|---|
| `password` or `apiKey` | `OLIVIADB_KEY`, `OLIVIADB_API_KEY` | API key (or OAuth bearer token when `token` is set or `user` is `token`/`bearer`). Must have the `read` and `write` scopes plus the schema profile grants needed by backfills. |
| `caFile` | `OLIVIADB_CA_FILE` | PEM file of the server certificate or CA (optional when trusted by the JVM). |
| `namespace` | — | Slash-separated agent-state prefix for Liquibase metadata (default `liquibase`). |
| `cli` | `OLIVIADB_CLI` | Path to the `oliviadb` binary used by `CliSchemaDeployer` (default `oliviadb`). |
| `store` | `OLIVIADB_STORE` | Local store directory for `oliviadb schema apply --store DIR`. |
| `schemaFile` | `OLIVIADB_SCHEMA_FILE` | Target `.olv` file atomically replaced after `oliviadb schema plan` succeeds. |

OliviaDB has no network API to hot-replace a running server's `.olv` schema; `CliSchemaDeployer`
plans with `oliviadb schema plan --json` and deploys to a local `--store`, atomically writes
`schemaFile`, and/or invokes an `afterDeploy` callback (for example restarting the server).

## Change types

### `deploySchema`

| Attribute | Required | Default | Description |
|---|---|---|---|
| `path` | one of `path` / `schema` | — | Path to the `.olv` resource loaded via Liquibase's `ResourceAccessor`. |
| `relativeToChangelogFile` | no | `false` | Resolve `path` relative to the changelog file. |
| `schema` | one of `path` / `schema` | — | Inline `.olv` schema text. |
| `allowBreaking` | no | `false` | When `false`, any breaking change reported by `oliviadb schema plan` fails the changeset. Set `true` to explicitly allow breaking changes (syntax errors from `oliviadb schema check` are always refused). |
| `checkProfiles` | no | `false` | Also run `oliviadb profile check` before deploying. |

### `backfillField`

| Attribute | Required | Default | Description |
|---|---|---|---|
| `type` | yes | — | Aggregate or child type path (for example `Customer/Account`). |
| `from` | yes | — | Source field name guarded by `check` in each transaction. |
| `to` | yes | — | Destination field name updated in each transaction. |
| `onlyDefault` | no | `false` | Only copy into nodes whose `to` field still holds its type default (`where <to> = default`). |
| `stepName` | no | changeset `id` | Key under agent-state namespace `["migrations"]`. |
| `pageSize` | no | `100` | Nodes per listing page (`1` to `1000`). |
| `concurrency` | no | `1` | Nodes within one page copied concurrently (`1` to `64`); the page checkpoint is written only after every node in the page succeeds. |
| `maxContentionRetries` | no | `8` | Retries per node when a concurrent writer changes `from` (HTTP 412). |
| `dryRun` | no | `false` | Examine and count without writing data or checkpoints. |

## Rollback and a stale lock

* **Rollback is refused** for both change types (`supportsRollback` is `false`): a deployed schema
  and a copied field are not undone automatically. Write a new changeset instead.
* **Lock after a crash.** The lock has no expiry. If a runner dies while holding it, clear it with
  Liquibase's `releaseLocks` command (`forceReleaseLock`); `listLocks` shows the holder and time.
* **Backfill after a crash** resumes from its checkpoint in `["migrations"]` when the changeset runs again.

## Minimal tested example

The YAML changelog below (`src/test/resources/changelogs/changelog-readme.yaml`) is executed
against a real OliviaDB server in `OliviaDbLiquibaseContainerTest.readmeYamlExampleRunsEndToEnd`:

```yaml
databaseChangeLog:
  - changeSet:
      id: 001-deploy-v2
      author: oliviadb
      changes:
        - deploySchema:
            path: schemas/bank-v2.olv
            checkProfiles: true
  - changeSet:
      id: 002-backfill-balance-v2
      author: oliviadb
      changes:
        - backfillField:
            type: Customer/Account
            from: balance
            to: balance_v2
            onlyDefault: true
            stepName: V001_yaml_balance_v2
            pageSize: 50
            concurrency: 2
```

Running it from Java with `OliviaDbClient` and `CliSchemaDeployer`:

```java
OliviaDbClient client = OliviaDbClient.builder(URI.create("https://localhost:8443"))
        .apiKey(System.getenv("OLIVIADB_API_KEY"))
        .caFile(Path.of("oliviadb-ca.pem"))
        .build();

SchemaDeployer deployer = CliSchemaDeployer.builder()
        .schemaFile(Path.of("/srv/oliviadb/bank.olv"))
        .afterDeploy(path -> restartServer(path))
        .build();

OliviaDbDatabase db = new OliviaDbDatabase(
        new OliviaDbConnection(client, URI.create("https://localhost:8443"), deployer));

try (Liquibase liquibase = new Liquibase(
        "changelogs/changelog-readme.yaml", new ClassLoaderResourceAccessor(), db)) {
    liquibase.update();
}
```

In XML changelogs, declare Liquibase's standard extension namespace
`xmlns:ext="http://www.liquibase.org/xml/ns/dbchangelog-ext"` and use `<ext:deploySchema .../>`
and `<ext:backfillField .../>` (see `src/test/resources/changelogs/changelog-e2e.xml`).

## Running it from the jar with Liquibase's command line

`tools/liquibase-jar-test.sh` (run by `check.sh` after `mvn install`) runs
`src/test/resources/jar-run/changelog.yaml` with `liquibase.integration.commandline.LiquibaseCommandLine`,
the built jar on the class path, a real `oliviadb` CLI and a TLS `oliviadb-server`: context `schema`
(`deploySchema`, which replaces the `schemaFile` of the URL), a restart of the server on that file,
then context `data` (`backfillField`), a check of every copied value and a second run that does
nothing. A running server has no call that replaces its schema, so the restart between the two
contexts is part of the procedure. Liquibase's command line needs picocli, which `liquibase-core`
declares optional: add it to the class path (`info.picocli:picocli:4.7.7`).
