<!-- SPDX-License-Identifier: Apache-2.0 -->
# oliviadb-kafka-connect

A [Kafka Connect](https://kafka.apache.org/documentation/#connect) sink connector that writes the
records of Kafka topics into [OliviaDB](https://olivia-db.com/) aggregates. Each record is one
whole-node write (`PUT /v1/aggregates/<path>`) or, for a tombstone or a delete marker, a delete.
Java 17 or later; built against the Connect API of Kafka 3.9.0.

## Install

Maven coordinates (the connector jar only; Connect needs its dependencies next to it, so use the archive below for a worker):

```xml
<dependency>
  <groupId>com.olivia-db</groupId>
  <artifactId>oliviadb-kafka-connect</artifactId>
  <version>0.7.0</version>
</dependency>
```

The plugin archive `oliviadb-kafka-connect-<version>-plugin.zip` is on the GitHub Release of each version
(<https://github.com/OliviaDB/oliviadb-java/releases>). It holds one directory with the connector jar,
`oliviadb-client` and its runtime dependencies (Jackson); the Connect API and the Kafka client are the
worker's own and are not in it. Unzip it into a directory of the worker's `plugin.path` and restart the worker:

```sh
unzip oliviadb-kafka-connect-0.7.0-plugin.zip -d /opt/kafka/plugins
```

`mvn package` builds the same archive as `target/oliviadb-kafka-connect-<version>-plugin.zip` (the same
sources give the same bytes). The connector classes are `com.oliviadb.kafka.connect.OliviaDbSinkConnector`
and `com.oliviadb.kafka.connect.OliviaDbSourceConnector`.

## Configuration

```json
{
  "name": "orders-to-oliviadb",
  "config": {
    "connector.class": "com.oliviadb.kafka.connect.OliviaDbSinkConnector",
    "topics": "orders",
    "key.converter": "org.apache.kafka.connect.json.JsonConverter",
    "key.converter.schemas.enable": "false",
    "value.converter": "org.apache.kafka.connect.json.JsonConverter",
    "value.converter.schemas.enable": "false",
    "oliviadb.url": "https://oliviadb:8443",
    "oliviadb.ca.file": "/etc/oliviadb/server.pem",
    "oliviadb.api.key": "${file:/etc/oliviadb/secrets.properties:api-key}",
    "oliviadb.path": "Customer/{key.customer}/Order/{key.no}",
    "oliviadb.fields": "total=value.amount,placed=value.created_at",
    "errors.tolerance": "all",
    "errors.deadletterqueue.topic.name": "orders-dlq"
  }
}
```

| Key | Meaning | Default |
|---|---|---|
| `oliviadb.url` | the server's base URL | required |
| `oliviadb.api.key` | an API key whose profile may insert, update and delete the nodes written | none |
| `oliviadb.ca.file` | PEM file of the server certificate to trust (note: the server image's self-signed certificate names only `localhost` unless `OLIVIADB_TLS_NAME=oliviadb` is set on the server container to match `https://oliviadb:8443`) | the JVM's trust store |
| `oliviadb.path` | path template of the node a record writes; placeholders `{key}`, `{key.a.b}`, `{value.a.b}`, `{topic}`, each percent-encoded as one key part (`/`, `~` and spaces are encoded) | required unless every topic has its own |
| `oliviadb.topic.<topic>.path` | the template of one topic | none |
| `oliviadb.fields` | `target=source` pairs (`value.a.b` or `key.a.b`); a bare name means `value.<name>`; a source that is absent or null writes null, which the server accepts for an optional field and refuses otherwise | empty: every top-level field of the value under its own name |
| `oliviadb.fields.exclude` | top-level fields not copied when there is no mapping | empty |
| `oliviadb.delete.on.null` | a record with a null value deletes the node and everything below it | `true` |
| `oliviadb.delete.field`, `oliviadb.delete.value` | a value field (`a.b`) whose text equals the value marks a delete record, e.g. `op` and `d` (Debezium), `__deleted` and `true` | none |
| `oliviadb.max.retries`, `oliviadb.retry.backoff.ms` | retries of a write that failed with a retryable error (503, 429, a connection error); then the task throws `RetriableException` and the worker delivers the batch again | 5, 500 |

A tombstone (a record with a null value) has no value, so its node can only be found when the path
template uses `{key}`, `{key.a.b}` and `{topic}`, never `{value...}`. With `oliviadb.delete.on.null` true
and a template that reads `{value...}` the connector logs a warning at start, and a tombstone fails
(or goes to the dead-letter queue and deletes nothing) with an error that names it. For a path built from
the value, delete with a marker in the value (`oliviadb.delete.field` and `oliviadb.delete.value`, e.g. Debezium's
`op` and `d`), or key the records by the node's key and use `{key}`.

Values become what the schema's field types take: a Connect `Decimal` the plain decimal text, a
`Timestamp` an RFC 3339 instant in UTC, a `Date` `yyyy-mm-dd`, a `Time` `hh:mm:ss.SSS`, bytes Base64,
a struct or map a nested object. A transformation beyond that is the job of Kafka's single message
transforms (`ExtractField`, `ReplaceField`, `TimestampConverter`, Debezium's `ExtractNewRecordState`),
which run before the sink.

## Delivery and idempotency

Kafka Connect delivers at least once: after a failure or a rebalance the worker gives a task records
it has already seen. The connector's writes are idempotent by their nature, not by a key: a `PUT`
writes the whole node, so the same record applied again leaves the same node, and a `DELETE` of a
node that is gone (404) counts as done. A redelivered batch is applied in order again from its
first record, so the node ends as the last record says. Two things follow:

* Each replay still writes a new version of the node (with the same content); `as_of` history grows
  by the replays.
* The connector sends no idempotency key (the server takes one on aggregate writes where the profile
  says `idempotency keep`), so a write whose answer was lost is repeated, not recognised. Records for one node must be in one partition (key them by the node's
  key) so that Kafka's order is the order of the writes.

A record the server or the mapping refuses (422, 409, a missing placeholder) fails the task, naming
topic, partition and offset; with `errors.tolerance=all` and a dead-letter queue the record goes
there and the batch goes on.

## Source connector: OliviaDB to Kafka

`com.oliviadb.kafka.connect.OliviaDbSourceConnector` publishes the [change stream](https://docs.olivia-db.com/latest/network-api/#change-stream-cdc)
(`GET /v1/changes`) of aggregates on topics. One change is one record: key the node's path (the changes of
one node stay in order in one partition), value the change as the server sent it (a map: `key`, `position`,
`path`, `op`, `before`, `after`, `layout`, ...), source offset the change's `position`. Use a value converter
that takes a map, such as `JsonConverter` with `schemas.enable=false`, and `StringConverter` for the key.

```json
{
  "name": "shelves-from-oliviadb",
  "config": {
    "connector.class": "com.oliviadb.kafka.connect.OliviaDbSourceConnector",
    "key.converter": "org.apache.kafka.connect.storage.StringConverter",
    "value.converter": "org.apache.kafka.connect.json.JsonConverter",
    "value.converter.schemas.enable": "false",
    "oliviadb.url": "https://oliviadb:8443",
    "oliviadb.api.key": "${file:/etc/oliviadb/secrets.properties:api-key}",
    "oliviadb.source.paths": "Shelf/*",
    "oliviadb.source.topic": "oliviadb.{aggregate}"
  }
}
```

| Key | Meaning | Default |
|---|---|---|
| `oliviadb.url`, `oliviadb.api.key`, `oliviadb.ca.file` | as for the sink (set `OLIVIADB_TLS_NAME=oliviadb` on the server container when connecting as `https://oliviadb:8443` with the image's self-signed certificate); the key's profile needs a `watch` grant on every path | required (url) |
| `oliviadb.source.paths` | paths of the stream: a prefix, or `*` in a key position (`Customer/*`, `Account/*/Entry`) | required |
| `oliviadb.source.topic` | topic template; `{aggregate}` is the first path segment, `{op}` the operation | `{aggregate}` |
| `oliviadb.source.from` | where a connector with no stored position starts: `now` or `start` (every change the server still keeps) | `now` |
| `oliviadb.source.batch.size`, `oliviadb.source.poll.ms` | most records per poll, wait for the first change | 500, 500 |
| `oliviadb.source.reconnect.backoff.ms` | pause before the stream is opened again | 1000 |

Delivery is at least once. Connect commits the `position` of the records it has published; after a
restart, or when the stream drops (the task opens it again by itself), the stream resumes after the
last position, so a change is never skipped. A change that was in flight at a crash is published
again: its `key` field is the same on every copy of the change, so a consumer drops what it has seen.
There is one task (the stream has one position). A stream the server refuses for good (401, 403, 410
for a position older than the history kept) fails the task with the status and the position; start the
connector again with `oliviadb.source.from` once the gap is accepted. A change the key's profile cannot
see is not reported; masks and `except` apply as for any change stream consumer. Both connectors were run on a Connect worker in distributed mode (`apache/kafka:3.9.1`); the
converters tested are Kafka's own (JSON and string). Delivery is at least once.

## Tests

`mvn test`: the mapping and the task against a server that follows the documented routes, and
`KafkaToOliviaDbTest` with a real Kafka broker in a container (Testcontainers 2, the
`apache/kafka:3.9.1` image; skipped without Docker, which needs `DOCKER_HOST` set to the Docker
socket on some machines). Set `OLIVIADB_SERVER_URL`, `OLIVIADB_API_KEY` and `OLIVIADB_CA_FILE` for a
server with the schema of `tools/sdk.olv` and that test writes into it instead. Both connectors were also run by hand on a Connect
worker in distributed mode, restarted in between, with Kafka's JSON and string converters.
Delivery is at least once. `OliviaDbSourceTaskTest` scripts the change stream; `KafkaFromOliviaDbTest` (needs `OLIVIADB_SERVER_URL` and `OLIVIADB_API_KEY`, and Docker) reads a real server's changes and publishes them to a real broker.
