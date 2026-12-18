// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.kafka.connect;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.OliviaDbException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.connect.json.JsonConverter;
import org.apache.kafka.connect.sink.SinkRecord;
import org.apache.kafka.connect.storage.StringConverter;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Real Kafka (a container of the Apache Kafka image) in front of the sink task. The records the
 * test produces are read back with a consumer and converted with Kafka's own {@code
 * StringConverter} and {@code JsonConverter}, as a Connect worker does, so topic, partition and
 * offset are the broker's. The task writes into a real OliviaDB server when {@code
 * OLIVIADB_SERVER_URL}, {@code OLIVIADB_API_KEY} (and {@code OLIVIADB_CA_FILE}) name one whose
 * schema is {@code tools/sdk.olv} (the {@code Shelf} aggregate); otherwise into the in-memory
 * server that follows the documented routes. Skipped without Docker.
 */
class KafkaToOliviaDbTest {
    private static KafkaContainer kafka;

    @BeforeAll
    static void start() {
        assumeTrue(DockerClientFactory.instance().isDockerAvailable(), "no Docker: Kafka container test skipped");
        kafka = new KafkaContainer(DockerImageName.parse("apache/kafka:3.9.1"));
        kafka.withLogConsumer(f -> System.err.print("[kafka] " + f.getUtf8String()));
        kafka.start();
    }

    @AfterAll
    static void stop() {
        if (kafka != null) {
            kafka.stop();
        }
    }

    private static void produce(String topic, String key, String json) {
        Map<String, Object> p = Map.of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
                ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class.getName(),
                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class.getName());
        try (var producer = new KafkaProducer<byte[], byte[]>(p)) {
            producer.send(new ProducerRecord<>(topic, key.getBytes(), json == null ? null : json.getBytes()))
                    .get();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Everything on the topic from the start, converted the way a worker converts it. */
    private static List<SinkRecord> readAll(String topic, int expected) {
        var sc = new StringConverter();
        sc.configure(Map.of(), true);
        var jc = new JsonConverter();
        jc.configure(Map.of("schemas.enable", "false"), false);
        Map<String, Object> c = new HashMap<>();
        c.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers());
        c.put(ConsumerConfig.GROUP_ID_CONFIG, "t-" + topic);
        c.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        c.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        c.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        List<SinkRecord> out = new ArrayList<>();
        try (var consumer = new KafkaConsumer<byte[], byte[]>(c)) {
            consumer.subscribe(List.of(topic));
            long end = System.nanoTime() + Duration.ofSeconds(60).toNanos();
            while (out.size() < expected && System.nanoTime() < end) {
                for (var r : consumer.poll(Duration.ofMillis(500))) {
                    var key = sc.toConnectData(topic, r.key());
                    var val = jc.toConnectData(topic, r.value());
                    out.add(new SinkRecord(
                            topic, r.partition(), key.schema(), key.value(), val.schema(), val.value(), r.offset()));
                }
            }
        }
        assertEquals(expected, out.size());
        return out;
    }

    private static boolean realServer() {
        return System.getenv("OLIVIADB_SERVER_URL") != null && System.getenv("OLIVIADB_API_KEY") != null;
    }

    @Test
    void recordsOfAKafkaTopicBecomeAggregatesAndAReplayChangesNothing() {
        String topic = "shelves";
        produce(topic, "k1", "{\"label\":\"Fiction\",\"qty\":3}");
        produce(topic, "k2", "{\"label\":\"Travel\",\"qty\":1}");
        produce(topic, "k1", "{\"label\":\"Fiction A-Z\",\"qty\":4}");
        produce(topic, "k2", null); // a tombstone
        produce(topic, "k3", "{\"label\":\"Poetry\",\"qty\":7}");
        List<SinkRecord> records = readAll(topic, 5);
        assertEquals(
                List.of(0L, 1L, 2L, 3L, 4L),
                records.stream().map(SinkRecord::kafkaOffset).toList());

        Map<String, String> props =
                Fixtures.props("oliviadb.path", "Shelf/{key}", "oliviadb.fields", "label,count=value.qty");
        var task = new OliviaDbSinkTask();
        Fixtures.Memory memory = new Fixtures.Memory();
        if (realServer()) {
            props.put("oliviadb.url", System.getenv("OLIVIADB_SERVER_URL"));
            props.put("oliviadb.api.key", System.getenv("OLIVIADB_API_KEY"));
            if (System.getenv("OLIVIADB_CA_FILE") != null) {
                props.put("oliviadb.ca.file", System.getenv("OLIVIADB_CA_FILE"));
            }
            task.start(props);
        } else {
            task.start(props, memory);
        }
        // The keys are unique to this run, so a server that keeps its data can be used again.
        task.put(records);
        task.put(records); // the worker delivers the batch again (at least once)
        task.put(records.subList(2, 5)); // and again from the middle

        if (realServer()) {
            var b = OliviaDbClient.builder(URI.create(System.getenv("OLIVIADB_SERVER_URL")))
                    .apiKey(System.getenv("OLIVIADB_API_KEY"));
            if (System.getenv("OLIVIADB_CA_FILE") != null) {
                b.caFile(Path.of(System.getenv("OLIVIADB_CA_FILE")));
            }
            var db = b.build();
            assertEquals(
                    "Fiction A-Z",
                    db.request("GET", "/v1/aggregates/Shelf/k1", null)
                            .path("fields")
                            .path("label")
                            .asText());
            assertEquals(
                    4,
                    db.request("GET", "/v1/aggregates/Shelf/k1", null)
                            .path("fields")
                            .path("count")
                            .asInt());
            assertEquals(
                    7,
                    db.request("GET", "/v1/aggregates/Shelf/k3", null)
                            .path("fields")
                            .path("count")
                            .asInt());
            var gone = org.junit.jupiter.api.Assertions.assertThrows(
                    OliviaDbException.class, () -> db.request("GET", "/v1/aggregates/Shelf/k2", null));
            assertEquals(404, gone.status());
            for (String k : List.of("k1", "k3")) {
                db.request("DELETE", "/v1/aggregates/Shelf/" + k, null);
            }
            db.close();
        } else {
            assertEquals(List.of("Shelf/k1", "Shelf/k3"), List.copyOf(memory.nodes.keySet()));
            assertEquals(Map.of("label", "Fiction A-Z", "count", 4L), memory.nodes.get("Shelf/k1"));
            assertNull(memory.nodes.get("Shelf/k2"));
        }
        task.stop();
    }
}
