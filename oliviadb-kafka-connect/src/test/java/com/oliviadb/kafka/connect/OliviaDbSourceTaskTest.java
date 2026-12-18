// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.kafka.connect;

import static com.oliviadb.kafka.connect.Fixtures.JSON;
import static com.oliviadb.kafka.connect.Fixtures.problem;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.oliviadb.client.WatchEvent;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.apache.kafka.common.config.ConfigException;
import org.apache.kafka.connect.errors.ConnectException;
import org.apache.kafka.connect.source.SourceRecord;
import org.apache.kafka.connect.source.SourceTaskContext;
import org.apache.kafka.connect.storage.OffsetStorageReader;
import org.junit.jupiter.api.Test;

class OliviaDbSourceTaskTest {
    private static WatchEvent change(String pos, String path, String op, String after) {
        var d = JSON.createObjectNode()
                .put("key", "k-" + pos)
                .put("position", pos)
                .put("path", path)
                .put("op", op);
        if (after != null) {
            d.putObject("after").put("name", after);
        }
        return new WatchEvent(pos, d);
    }

    /** A server whose successive connections deliver the given runs of changes, then end (or fail). */
    private static final class Script implements OliviaDbSourceTask.Stream {
        final List<String> starts = new CopyOnWriteArrayList<>();
        final List<List<WatchEvent>> runs;
        final List<RuntimeException> failures = new CopyOnWriteArrayList<>();

        Script(List<List<WatchEvent>> runs) {
            this.runs = new ArrayList<>(runs);
        }

        @Override
        public Iterator<WatchEvent> open(List<String> paths, String from) {
            starts.add(from);
            if (!failures.isEmpty()) {
                throw failures.remove(0);
            }
            if (runs.isEmpty()) {
                // the stream stays open and quiet
                return new Iterator<>() {
                    public boolean hasNext() {
                        try {
                            Thread.sleep(60_000);
                        } catch (InterruptedException e) {
                            throw new IllegalStateException(e);
                        }
                        return false;
                    }

                    public WatchEvent next() {
                        throw new IllegalStateException();
                    }
                };
            }
            return runs.remove(0).iterator();
        }

        @Override
        public void close() {}
    }

    private static OliviaDbSourceTask start(Script s, Map<String, Object> stored, String... kv) {
        Map<String, String> p = new java.util.HashMap<>(Fixtures.props(kv));
        p.putIfAbsent("oliviadb.source.paths", "Customer/*,Account");
        p.putIfAbsent("oliviadb.source.poll.ms", "2000");
        p.putIfAbsent("oliviadb.source.reconnect.backoff.ms", "5");
        var t = new OliviaDbSourceTask();
        t.initialize(new SourceTaskContext() {
            public Map<String, String> configs() {
                return p;
            }

            public OffsetStorageReader offsetStorageReader() {
                return new OffsetStorageReader() {
                    public <T> Map<String, Object> offset(Map<String, T> partition) {
                        return stored;
                    }

                    public <T> Map<Map<String, T>, Map<String, Object>> offsets(Collection<Map<String, T>> partitions) {
                        return Map.of();
                    }
                };
            }
        });
        t.start(p, s);
        return t;
    }

    private static List<SourceRecord> drain(OliviaDbSourceTask t, int want) throws InterruptedException {
        List<SourceRecord> all = new ArrayList<>();
        while (all.size() < want) {
            var got = t.poll();
            assertTrue(got != null, "poll returned nothing after " + all.size() + " of " + want);
            all.addAll(got);
        }
        return all;
    }

    @Test
    void eachChangeIsOneRecordWithItsPositionAsTheSourceOffset() throws Exception {
        var s = new Script(List.of(List.of(
                change("p1", "Customer/C1", "insert", "Ada"), change("p2", "Account/A1/Entry/1", "insert", "x"))));
        var t = start(s, null);
        var r = drain(t, 2);
        t.stop();
        assertEquals("Customer", r.get(0).topic());
        assertEquals("Account", r.get(1).topic());
        assertEquals("Customer/C1", r.get(0).key());
        assertEquals(Map.of("position", "p1"), r.get(0).sourceOffset());
        var v = (Map<?, ?>) r.get(0).value();
        assertEquals("insert", v.get("op"));
        assertEquals("k-p1", v.get("key"));
        assertEquals(Map.of("name", "Ada"), v.get("after"));
        assertEquals("now", s.starts.get(0)); // nothing stored: the configured start
    }

    @Test
    void aRestartResumesAfterTheStoredPosition() throws Exception {
        var s = new Script(List.of(List.of(change("p8", "Customer/C1", "update", "B"))));
        var t = start(s, Map.of("position", "p7"));
        drain(t, 1);
        t.stop();
        assertEquals("p7", s.starts.get(0));
    }

    @Test
    void aDroppedStreamIsOpenedAgainFromTheLastPositionWithoutLosingOrRepeating() throws Exception {
        var s = new Script(List.of(
                List.of(change("p1", "Customer/C1", "insert", "a"), change("p2", "Customer/C2", "insert", "b")),
                List.of(change("p3", "Customer/C3", "insert", "c"))));
        var t = start(s, null, "oliviadb.source.from", "start");
        var r = drain(t, 3);
        t.stop();
        assertEquals(
                List.of("p1", "p2", "p3"),
                r.stream().map(x -> x.sourceOffset().get("position")).toList());
        assertEquals("start", s.starts.get(0));
        assertEquals("p2", s.starts.get(1));
    }

    @Test
    void aStreamThatCannotConnectIsRetriedAndARefusalThatWillNotChangeFailsTheTask() throws Exception {
        var s = new Script(List.of(List.of(change("p1", "Customer/C1", "insert", "a"))));
        s.failures.add(problem(503, true, "unavailable"));
        var t = start(s, null);
        drain(t, 1);
        t.stop();
        assertEquals(2, s.starts.size());

        var gone = new Script(List.of());
        gone.failures.add(problem(410, false, "gone"));
        var t2 = start(gone, Map.of("position", "old"), "oliviadb.source.poll.ms", "50");
        Thread.sleep(300);
        var e = assertThrows(ConnectException.class, t2::poll);
        assertTrue(e.getMessage().contains("410") && e.getMessage().contains("old"), e.getMessage());
        t2.stop();
    }

    @Test
    void aQuietStreamPollsEmpty() throws Exception {
        var t = start(new Script(List.of()), null, "oliviadb.source.poll.ms", "20");
        assertNull(t.poll());
        t.stop();
    }

    @Test
    void theTopicComesFromATemplate() throws Exception {
        var s = new Script(List.of(List.of(change("p1", "Customer/C1", "delete", null))));
        var t = start(s, null, "oliviadb.source.topic", "olv.{aggregate}.{op}");
        assertEquals("olv.Customer.delete", drain(t, 1).get(0).topic());
        t.stop();
    }

    @Test
    void aBadConfigurationIsRefusedAtStart() {
        assertThrows(ConfigException.class, () -> new OliviaDbSourceConfig(Fixtures.props()));
        assertThrows(
                ConfigException.class,
                () -> new OliviaDbSourceConfig(
                        Fixtures.props("oliviadb.source.paths", "A", "oliviadb.source.from", "x")));
        assertThrows(
                ConfigException.class, () -> new OliviaDbSourceConfig(Fixtures.props("oliviadb.source.paths", " , ")));
        new OliviaDbSourceConnector().start(Fixtures.props("oliviadb.source.paths", "A"));
    }
}
