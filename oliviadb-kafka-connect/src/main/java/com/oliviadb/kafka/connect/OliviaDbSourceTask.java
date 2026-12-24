// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.kafka.connect;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.OliviaDbException;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.connect.errors.ConnectException;
import org.apache.kafka.connect.source.SourceRecord;
import org.apache.kafka.connect.source.SourceTask;

/**
 * Reads the change stream and publishes each change as one record: key the node's path (changes of
 * one node stay in order in one partition), value the change as the server sent it (a map: key,
 * position, path, op, before, after, layout...), source offset the change's {@code position}. After
 * a restart the stream resumes after the last position Connect committed, so every change is
 * delivered at least once; the change's own {@code key} (identical on every copy of the source)
 * lets a consumer drop a repeat.
 */
public final class OliviaDbSourceTask extends SourceTask {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(OliviaDbSourceTask.class);

    /** What the task needs of the server; the tests replace it. */
    public interface Stream extends AutoCloseable {
        /** The changes after {@code from} (start, now or a position), one event per change, until the connection ends. */
        Iterator<com.oliviadb.client.WatchEvent> open(List<String> paths, String from);

        @Override
        void close();
    }

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Object END = new Object();

    private OliviaDbSourceConfig config;
    private Stream server;
    private Map<String, String> partition;
    private volatile String position;
    private final BlockingQueue<Object> queue = new LinkedBlockingQueue<>(10_000);
    private volatile boolean running;
    private volatile RuntimeException failure;
    private Thread reader;

    @Override
    public void start(Map<String, String> props) {
        config = new OliviaDbSourceConfig(props);
        var b = OliviaDbClient.builder(URI.create(config.url()));
        if (config.apiKey() != null) {
            b.apiKey(config.apiKey());
        }
        String ca = config.getString(OliviaDbSourceConfig.CA_FILE);
        if (ca != null) {
            b.caFile(Path.of(ca));
        }
        OliviaDbClient client = b.build();
        start(props, new Stream() {
            @Override
            public Iterator<com.oliviadb.client.WatchEvent> open(List<String> paths, String from) {
                return client.changeStream(paths, from);
            }

            @Override
            public void close() {
                client.close();
            }
        });
    }

    /** Start with a given server connection (tests). */
    void start(Map<String, String> props, Stream server) {
        config = new OliviaDbSourceConfig(props);
        this.server = server;
        partition = Map.of("paths", String.join(",", config.paths()));
        Map<String, Object> stored =
                context == null ? null : context.offsetStorageReader().offset(partition);
        position = stored == null ? null : (String) stored.get("position");
        running = true;
        reader = new Thread(this::read, "oliviadb-source");
        reader.setDaemon(true);
        reader.start();
    }

    private void read() {
        while (running) {
            String from = position != null ? position : config.getString(OliviaDbSourceConfig.FROM);
            try {
                Iterator<com.oliviadb.client.WatchEvent> it = server.open(config.paths(), from);
                try {
                    // "now" is fixed by the server at the start of the stream: a stream that drops before its
                    // first change must not start again from a later "now" and lose what came between.
                    if (position == null && it instanceof com.oliviadb.client.ChangeEvents ce) {
                        ce.startPosition().ifPresent(p -> position = p);
                    }
                    while (running && it.hasNext()) {
                        var e = it.next();
                        queue.put(e);
                        position = e.id();
                    }
                } finally {
                    if (it instanceof AutoCloseable c) {
                        try {
                            c.close();
                        } catch (Exception ignored) {
                            // closing a dropped stream
                        }
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (OliviaDbException e) {
                // 5xx and 429 and a refused connection come back; a refusal that will not change does not.
                if (!e.retryable() && e.status() >= 400 && e.status() < 500 && e.status() != 429) {
                    failure = new ConnectException(
                            "change stream refused (" + e.status() + ") from " + from + ": " + e.getMessage(), e);
                    return;
                }
                LOG.warn("change stream from {} failed, opening it again: {}", from, e.getMessage());
            } catch (RuntimeException e) {
                // a dropped connection: open it again from the last position
                LOG.warn("change stream from {} ended, opening it again: {}", from, e.toString());
            }
            if (!running) {
                return;
            }
            try {
                Thread.sleep(config.getLong(OliviaDbSourceConfig.RECONNECT_MS));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    @Override
    public List<SourceRecord> poll() throws InterruptedException {
        List<SourceRecord> out = new ArrayList<>();
        int max = config.getInt(OliviaDbSourceConfig.BATCH);
        Object first = queue.poll(config.getLong(OliviaDbSourceConfig.POLL_MS), TimeUnit.MILLISECONDS);
        if (first == null) {
            if (failure != null) {
                throw failure;
            }
            return null;
        }
        Object o = first;
        while (o != null && out.size() < max) {
            out.add(record((com.oliviadb.client.WatchEvent) o));
            o = out.size() < max ? queue.poll() : null;
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private SourceRecord record(com.oliviadb.client.WatchEvent e) {
        JsonNode d = e.data();
        Map<String, Object> value = JSON.convertValue(d, Map.class);
        String path = d.path("path").asText("");
        String aggregate = path.contains("/") ? path.substring(0, path.indexOf('/')) : path;
        String topic = config.getString(OliviaDbSourceConfig.TOPIC)
                .replace("{aggregate}", aggregate)
                .replace("{op}", d.path("op").asText(""));
        if (e.id() == null || e.id().isEmpty()) {
            throw new ConnectException("a change without a position cannot be resumed: " + d);
        }
        return new SourceRecord(partition, Map.of("position", e.id()), topic, null, null, path, null, value);
    }

    @Override
    public void stop() {
        running = false;
        if (reader != null) {
            reader.interrupt();
        }
        if (server != null) {
            server.close();
        }
    }

    @Override
    public String version() {
        return "0.6.11";
    }
}
