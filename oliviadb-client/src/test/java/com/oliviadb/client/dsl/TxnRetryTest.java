// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import static org.junit.jupiter.api.Assertions.*;

import com.oliviadb.client.NativeClient;
import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.OliviaDbException;
import com.sun.net.httpserver.HttpServer;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * OliviaDB/oliviadb#262: a transaction runs again only when that can change the request, and rides
 * out 503 busy (not carried out: spec server-limits.md section 8) on the native transport as the HTTP
 * client does.
 */
class TxnRetryTest {
    record Account() {}

    static final ModelType<Account> ACCOUNT = ModelType.<Account>of("Account", "old")
            .field(1, "balance", FieldType.INT64)
            .build(row -> new Account());

    record AccountPath(Path path) implements NodePath<Account> {
        public ModelType<Account> type() {
            return ACCOUNT;
        }
    }

    @Test
    void aVersionTheCallerGaveIsNotSentAgain() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/txn", x -> {
            requests.incrementAndGet();
            x.getRequestBody().readAllBytes();
            byte[] answer = "{\"type\":\"precondition-failed\",\"status\":412}".getBytes(StandardCharsets.UTF_8);
            x.sendResponseHeaders(412, answer.length);
            x.getResponseBody().write(answer);
            x.close();
        });
        server.start();
        try (OliviaDbClient client = OliviaDbClient.builder(
                        URI.create("http://127.0.0.1:" + server.getAddress().getPort()))
                .apiKey("test")
                .build()) {
            Db db = new Db(client);
            var account = new AccountPath(Path.root("Account").key("A1"));
            AtomicInteger runs = new AtomicInteger();
            assertThrows(
                    OliviaDbException.PreconditionFailedException.class,
                    () -> db.txn(tx -> {
                        runs.incrementAndGet();
                        tx.unchangedSince(account, 10);
                    }));
            assertEquals(1, requests.get(), "the same request is not sent again");
            assertEquals(2, runs.get(), "the function ran again, built the same request, and stopped");
            requests.set(0);
            assertThrows(
                    OliviaDbException.PreconditionFailedException.class,
                    () -> db.txnValue(
                            tx -> {
                                tx.unchangedSince(account, tx.attempt());
                                return null;
                            },
                            2));
            assertEquals(3, requests.get(), "a version read afresh by each run is a new request");
            requests.set(0);
            assertThrows(
                    java.util.concurrent.ExecutionException.class,
                    () -> db.txnValueAsync(tx -> {
                                tx.unchangedSince(account, 10);
                                return null;
                            })
                            .get());
            assertEquals(1, requests.get(), "also asynchronously");
        } finally {
            server.stop(0);
        }
    }

    /** A native server that answers its first {@code busy} requests 503 busy, then an empty commit. */
    static int server(int busy, AtomicInteger requests) throws IOException {
        ServerSocket ss = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        Thread t = new Thread(() -> {
            try (ss;
                    Socket s = ss.accept()) {
                DataInputStream in = new DataInputStream(s.getInputStream());
                OutputStream out = s.getOutputStream();
                read(in);
                read(in);
                out.write(frame(0x02, 1, new byte[] {0, 1, 4, 't', 'e', 's', 't', 0, 0x10, 0, 0, 0}));
                out.write(frame(0x04, 1, new byte[] {1, 't', 1, 'p'}));
                out.flush();
                while (true) {
                    int[] f = read(in);
                    if (f == null) {
                        return;
                    }
                    if (f[0] != 0x10) {
                        continue;
                    }
                    if (requests.incrementAndGet() <= busy) {
                        out.write(frame(
                                0x14,
                                f[1],
                                body(
                                        503,
                                        "{\"status\":503,\"type\":\"https://olivia-db.com/problems/busy\","
                                                + "\"detail\":\"busy; retry\",\"retryable\":true}")));
                    } else {
                        out.write(frame(0x13, f[1], body(200, "{\"version\":10,\"results\":[]}")));
                    }
                    out.flush();
                }
            } catch (IOException e) {
                // the test ended
            }
        });
        t.setDaemon(true);
        t.start();
        return ss.getLocalPort();
    }

    static int[] read(DataInputStream in) throws IOException {
        int len;
        try {
            len = in.readInt();
        } catch (EOFException e) {
            return null;
        }
        byte[] f = new byte[len];
        in.readFully(f);
        return new int[] {f[0] & 0xFF, ByteBuffer.wrap(f, 2, 4).getInt()};
    }

    static byte[] frame(int op, int stream, byte[] body) {
        return ByteBuffer.allocate(10 + body.length)
                .putInt(6 + body.length)
                .put((byte) op)
                .put((byte) 0)
                .putInt(stream)
                .put(body)
                .array();
    }

    /** {status u16}{json, length as a varint}. */
    static byte[] body(int status, String json) {
        byte[] j = json.getBytes(StandardCharsets.UTF_8);
        assertTrue(j.length < 16384);
        byte[] len = j.length < 128
                ? new byte[] {(byte) j.length}
                : new byte[] {(byte) (j.length | 0x80), (byte) (j.length >> 7)};
        return ByteBuffer.allocate(2 + len.length + j.length)
                .putShort((short) status)
                .put(len)
                .put(j)
                .array();
    }

    @Test
    void aTransactionAnsweredBusyOnTheNativeTransportIsSentAgain() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        try (NativeClient c = NativeClient.connectTcp("127.0.0.1", server(2, requests), "token", "k")
                .keepalive(null)) {
            Db db = new Db(c);
            var account = new AccountPath(Path.root("Account").key("A1"));
            db.txn(tx -> tx.unchangedSince(account, 10));
            assertEquals(3, requests.get(), "twice busy, then carried out");
        }
    }

    @Test
    void decodeAndSchemaFailuresAreOliviaDbExceptionsWithTheirOwnMessage() {
        for (OliviaDbException e :
                new OliviaDbException[] {new DecodeException("a.b: missing"), new SchemaMismatchException("a.b: layout")
                }) {
            assertEquals(0, e.status());
            assertFalse(e.retryable());
        }
        assertEquals("a.b: missing", new DecodeException("a.b: missing").getMessage());
        assertEquals(
                "N/1: a.b: layout",
                new SchemaMismatchException("a.b: layout").at("N/1").getMessage());
    }

    @Test
    void readsAnsweredBusyOnTheNativeTransportAreSentAgain() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        try (NativeClient c = NativeClient.connectTcp("127.0.0.1", server(2, requests), "token", "k")
                .keepalive(null)) {
            // the server's answer after the busy ones is a JSON frame: a count reads it
            var counted = c.count(false, "Account", java.util.Map.of("count", "true"));
            assertEquals(10, counted.get("version").asInt());
            assertEquals(3, requests.get(), "twice busy, then answered");
        }
    }

    @Test
    void aReadIsGivenUpAfterTheBusyRetryTime() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        try (NativeClient c = NativeClient.connectTcp("127.0.0.1", server(1000, requests), "token", "k")
                .keepalive(null)
                .busyRetry(java.time.Duration.ofMillis(300))) {
            var e = assertThrows(OliviaDbException.class, () -> c.get("Account/A1", java.util.Map.of()));
            assertEquals(503, e.status());
            assertTrue(requests.get() >= 2, "sent again: " + requests.get());
        }
        requests.set(0);
        try (NativeClient c = NativeClient.connectTcp("127.0.0.1", server(1000, requests), "token", "k")
                .keepalive(null)
                .busyRetry(null)) {
            assertEquals(
                    503,
                    assertThrows(OliviaDbException.class, () -> c.get("Account/A1", java.util.Map.of()))
                            .status());
            assertEquals(1, requests.get());
        }
    }
}
