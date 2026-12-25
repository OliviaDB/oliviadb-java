// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import static org.junit.jupiter.api.Assertions.*;

import com.oliviadb.client.OliviaDbClient;
import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;

/**
 * OliviaDB/oliviadb#351, spec sdk-dsl.md 3: before the k-th further run after a 412 the transaction
 * function waits 1 ms to min(20 * 2^(k-1), 200) ms, so writers of one record do not push each other
 * out.
 */
class TxnPauseTest {
    record Account() {}

    static final ModelType<Account> ACCOUNT = ModelType.<Account>of("Account", "old")
            .field(1, "balance", FieldType.INT64)
            .build(row -> new Account());

    record AccountPath(Path path) implements NodePath<Account>, CanGet {
        public ModelType<Account> type() {
            return ACCOUNT;
        }
    }

    @Test
    void aBusyPauseIsDrawnFromItsUpperHalf() {
        var drawn = java.util.stream.LongStream.range(0, 200)
                .map(i -> Db.jittered(200))
                .toArray();
        assertTrue(java.util.Arrays.stream(drawn).allMatch(d -> d >= 100 && d <= 200));
        assertTrue(java.util.Arrays.stream(drawn).distinct().count() > 1, "not one value for all callers");
    }

    @Test
    void thePauseIsDrawnUpToAnEndThatDoublesUpTo200ms() {
        long[] ends = {20, 40, 80, 160, 200, 200, 200};
        for (int k = 1; k <= ends.length; k++) {
            int run = k;
            var drawn = LongStream.range(0, 20_000).map(i -> Db.retryDelay(run)).summaryStatistics();
            assertEquals(1, drawn.getMin(), "run " + k);
            assertEquals(ends[k - 1], drawn.getMax(), "run " + k);
        }
        assertTrue(Db.retryDelay(1000) <= 200, "no overflow");
    }

    // 4 writers and 3 further runs: a run fails only when another writer committed between its read and its commit,
    // so 4 writers cannot run out, however late a loaded machine wakes them.
    @Test
    void writersOfOneRecordAllFinishWithinTheDefaultRetries() throws Exception {
        AtomicLong version = new AtomicLong(1);
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        var threads = Executors.newFixedThreadPool(8);
        server.setExecutor(threads);
        var since = Pattern.compile("\"since\":(\\d+)");
        server.createContext("/v1/", x -> {
            String sent = new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            try {
                Thread.sleep(ThreadLocalRandom.current().nextLong(1, 3));
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            int status = 200;
            String answer;
            if (x.getRequestURI().getPath().equals("/v1/txn")) {
                var m = since.matcher(sent);
                assertTrue(m.find(), sent);
                long read = Long.parseLong(m.group(1));
                if (version.compareAndSet(read, read + 1)) {
                    answer = "{\"version\":" + (read + 1) + ",\"results\":[{\"op\":\"unchanged\"}]}";
                } else {
                    status = 412;
                    answer = "{\"type\":\"precondition-failed\",\"status\":412}";
                }
            } else {
                answer = "{\"type\":\"Account\",\"path\":\"Account/A1\",\"layout\":\"old\",\"version\":" + version.get()
                        + ",\"key\":{},\"fields\":{\"balance\":1}}";
            }
            byte[] bytes = answer.getBytes(StandardCharsets.UTF_8);
            x.sendResponseHeaders(status, bytes.length);
            x.getResponseBody().write(bytes);
            x.close();
        });
        server.start();
        var writers = Executors.newFixedThreadPool(4);
        try (OliviaDbClient client = OliviaDbClient.builder(
                        URI.create("http://127.0.0.1:" + server.getAddress().getPort()))
                .apiKey("test")
                .build()) {
            Db db = new Db(client);
            var account = new AccountPath(Path.root("Account").key("A1"));
            for (int round = 0; round < 5; round++) {
                long before = version.get();
                List<CompletableFuture<Void>> done = new ArrayList<>();
                for (int i = 0; i < 4; i++) {
                    done.add(CompletableFuture.runAsync(() -> db.txn(t -> t.read(account)), writers));
                }
                CompletableFuture.allOf(done.toArray(CompletableFuture[]::new)).get();
                assertEquals(before + 4, version.get());
            }
        } finally {
            server.stop(0);
            threads.shutdown();
            writers.shutdown();
        }
    }
}
