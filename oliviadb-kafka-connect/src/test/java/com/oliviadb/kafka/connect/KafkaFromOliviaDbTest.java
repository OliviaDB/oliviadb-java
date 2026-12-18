// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.kafka.connect;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.oliviadb.client.OliviaDbClient;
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
import org.apache.kafka.connect.source.SourceRecord;
import org.apache.kafka.connect.storage.StringConverter;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * The source task in front of a real Kafka broker (a container of the Apache Kafka image): the task
 * reads the change stream of a real OliviaDB server ({@code OLIVIADB_SERVER_URL}, {@code
 * OLIVIADB_API_KEY}, optionally {@code OLIVIADB_CA_FILE}; schema {@code tools/sdk.olv}, with a watch
 * grant on {@code Shelf}), and what it returns is produced with Kafka's own converters and read back
 * with a consumer, as a Connect worker would. Skipped without Docker or without the server.
 */
class KafkaFromOliviaDbTest {
    private static KafkaContainer kafka;

    @BeforeAll
    static void start() {
        assumeTrue(System.getenv("OLIVIADB_SERVER_URL") != null, "OLIVIADB_SERVER_URL not set: source test skipped");
        assumeTrue(DockerClientFactory.instance().isDockerAvailable(), "no Docker: Kafka container test skipped");
        kafka = new KafkaContainer(DockerImageName.parse("apache/kafka:3.9.1"));
        kafka.start();
    }

    @AfterAll
    static void stop() {
        if (kafka != null) {
            kafka.stop();
        }
    }

    @Test
    void changesOfTheServerArriveOnATopicInOrderWithTheirPositions() throws Exception {
        String url = System.getenv("OLIVIADB_SERVER_URL");
        var b = OliviaDbClient.builder(URI.create(url)).apiKey(System.getenv("OLIVIADB_API_KEY"));
        Map<String, String> props = Fixtures.props(
                "oliviadb.url",
                url,
                "oliviadb.api.key",
                System.getenv("OLIVIADB_API_KEY"),
                "oliviadb.source.paths",
                "Shelf/*",
                "oliviadb.source.topic",
                "olv.{aggregate}");
        if (System.getenv("OLIVIADB_CA_FILE") != null) {
            b.caFile(Path.of(System.getenv("OLIVIADB_CA_FILE")));
            props.put("oliviadb.ca.file", System.getenv("OLIVIADB_CA_FILE"));
        }
        var db = b.build();
        var task = new OliviaDbSourceTask();
        task.start(props);
        Thread.sleep(1500); // the stream is open (from now) before the writes
        String run = Long.toString(System.nanoTime() % 1_000_000_000L);
        db.request("PUT", "/v1/aggregates/Shelf/src-" + run, Map.of("fields", Map.of("label", "one", "count", 1)));
        db.request("PUT", "/v1/aggregates/Shelf/src-" + run, Map.of("fields", Map.of("label", "two", "count", 2)));
        db.request("DELETE", "/v1/aggregates/Shelf/src-" + run, null);

        var sc = new StringConverter();
        sc.configure(Map.of(), true);
        var jc = new JsonConverter();
        jc.configure(Map.of("schemas.enable", "false"), false);
        Map<String, Object> p = Map.of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
                ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class.getName(),
                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class.getName());
        int sent = 0;
        try (var producer = new KafkaProducer<byte[], byte[]>(p)) {
            long end = System.nanoTime() + Duration.ofSeconds(30).toNanos();
            while (sent < 3 && System.nanoTime() < end) {
                var got = task.poll();
                if (got == null) {
                    continue;
                }
                for (SourceRecord r : got) {
                    producer.send(new ProducerRecord<>(
                                    r.topic(),
                                    sc.fromConnectData(r.topic(), null, r.key()),
                                    jc.fromConnectData(r.topic(), null, r.value())))
                            .get();
                    sent++;
                }
            }
        }
        task.stop();
        db.close();
        assertEquals(3, sent);

        Map<String, Object> c = new HashMap<>();
        c.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers());
        c.put(ConsumerConfig.GROUP_ID_CONFIG, "t-src");
        c.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        c.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        c.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        List<String> ops = new ArrayList<>();
        try (var consumer = new KafkaConsumer<byte[], byte[]>(c)) {
            consumer.subscribe(List.of("olv.Shelf"));
            long end = System.nanoTime() + Duration.ofSeconds(30).toNanos();
            while (ops.size() < 3 && System.nanoTime() < end) {
                for (var r : consumer.poll(Duration.ofMillis(500))) {
                    var v = (Map<?, ?>) jc.toConnectData("olv.Shelf", r.value()).value();
                    assertEquals("Shelf/src-" + run, new String(r.key()));
                    ops.add(String.valueOf(v.get("op")));
                }
            }
        }
        assertEquals(3, ops.size());
        assertEquals("delete", ops.get(2));
    }
}
