// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.kafka.connect;

import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.OliviaDbException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Map;
import org.apache.kafka.connect.errors.ConnectException;
import org.apache.kafka.connect.errors.DataException;
import org.apache.kafka.connect.errors.RetriableException;
import org.apache.kafka.connect.sink.ErrantRecordReporter;
import org.apache.kafka.connect.sink.SinkRecord;
import org.apache.kafka.connect.sink.SinkTask;

/**
 * Applies each record in order. A record is one whole-node {@code PUT} or one {@code DELETE},
 * both idempotent: a batch the worker delivers again after a failure or a rebalance (Kafka
 * Connect is at least once) leaves the same nodes as the first delivery, because the later
 * records of the batch are applied again too.
 */
public final class OliviaDbSinkTask extends SinkTask {
    /** What the task needs of the server; the tests replace it. */
    public interface Server extends AutoCloseable {
        /** Send one request; throws {@link OliviaDbException} for an HTTP error. */
        void send(String method, String path, Object body);

        @Override
        void close();
    }

    private OliviaDbSinkConfig config;
    private RecordMapper mapper;
    private Server server;
    private ErrantRecordReporter reporter;

    @Override
    public void start(Map<String, String> props) {
        config = new OliviaDbSinkConfig(props);
        var b = OliviaDbClient.builder(URI.create(config.url()));
        if (config.apiKey() != null) {
            b.apiKey(config.apiKey());
        }
        String ca = config.getString(OliviaDbSinkConfig.CA_FILE);
        if (ca != null) {
            b.caFile(Path.of(ca));
        }
        OliviaDbClient client = b.build();
        start(props, new Server() {
            @Override
            public void send(String method, String path, Object body) {
                client.request(method, path, body);
            }

            @Override
            public void close() {
                client.close();
            }
        });
    }

    /** Start with a given server connection (tests). */
    void start(Map<String, String> props, Server server) {
        config = new OliviaDbSinkConfig(props);
        mapper = new RecordMapper(config);
        this.server = server;
        try {
            reporter = context.errantRecordReporter();
        } catch (NoSuchMethodError | NoClassDefFoundError | NullPointerException e) {
            reporter = null; // a worker older than Kafka 2.6, or no context (tests): no dead-letter queue
        }
    }

    @Override
    public void put(Collection<SinkRecord> records) {
        for (SinkRecord r : records) {
            try {
                apply(mapper.map(r));
            } catch (DataException | BadRequest e) {
                // A record the server or the mapping refuses: it will never succeed. With
                // errors.tolerance=all and a dead-letter queue the worker routes it there;
                // otherwise the task fails (the worker's default), naming the record.
                if (reporter == null) {
                    throw new ConnectException(
                            "record " + r.topic() + "-" + r.kafkaPartition() + "@" + r.kafkaOffset() + ": "
                                    + e.getMessage(),
                            e);
                }
                reporter.report(r, e);
            }
        }
    }

    private static final class BadRequest extends RuntimeException {
        BadRequest(OliviaDbException e) {
            super(e.getMessage(), e);
        }
    }

    private void apply(RecordMapper.Write w) {
        int max = config.getInt(OliviaDbSinkConfig.MAX_RETRIES);
        long wait = config.getLong(OliviaDbSinkConfig.RETRY_BACKOFF_MS);
        for (int attempt = 0; ; attempt++) {
            try {
                server.send(w.delete() ? "DELETE" : "PUT", w.path(), w.delete() ? null : Map.of("fields", w.fields()));
                return;
            } catch (OliviaDbException e) {
                if (w.delete() && e.status() == 404) {
                    return; // already gone: the same end state
                }
                if (!transient_(e)) {
                    throw new BadRequest(e);
                }
                if (attempt >= max) {
                    throw new RetriableException(e.getMessage(), e);
                }
            } catch (UncheckedIOException e) {
                if (attempt >= max) {
                    throw new RetriableException(e.getMessage(), e);
                }
            }
            try {
                Thread.sleep(Math.min(30_000L, wait << Math.min(attempt, 6)));
            } catch (InterruptedException i) {
                Thread.currentThread().interrupt();
                throw new ConnectException("interrupted", i);
            }
        }
    }

    private static boolean transient_(OliviaDbException e) {
        return e.retryable() || e.status() == 429 || e.status() >= 500;
    }

    @Override
    public void stop() {
        if (server != null) {
            server.close();
            server = null;
        }
    }

    @Override
    public String version() {
        return "0.6.11";
    }
}
