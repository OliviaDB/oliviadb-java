// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import static org.junit.jupiter.api.Assertions.*;

import com.oliviadb.client.OliviaDbClient;
import com.sun.net.httpserver.HttpServer;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * OliviaDB/oliviadb#114: {@code sum}, {@code min} and {@code max} of a listing send {@code
 * aggregate=OP:FIELD} and combine the pages (core spec/native-protocol.md 4.7: the sum of the pages'
 * sums, the least of their minimums), against a stub that answers as the spec writes it.
 */
class AggregateFieldsTest {
    private HttpServer server;
    private final List<String> asked = new CopyOnWriteArrayList<>();
    private final Queue<String> answers = new ArrayDeque<>();
    private int status = 200;

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    private Db db(String... pages) throws Exception {
        answers.addAll(List.of(pages));
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", x -> {
            asked.add(x.getRequestURI().toString());
            byte[] b = (status == 200 ? answers.remove() : "{\"title\":\"refused by access profile\",\"status\":403}")
                    .getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().add("content-type", "application/json");
            x.sendResponseHeaders(status, b.length);
            x.getResponseBody().write(b);
            x.close();
        });
        server.start();
        return new HttpDb(OliviaDbClient.builder(
                        URI.create("http://127.0.0.1:" + server.getAddress().getPort()))
                .apiKey("k")
                .build());
    }

    private static String page(String op, String field, String value, String next) {
        return "{\"count\":2,\"scanned\":2,\"next\":" + (next == null ? "null" : "\"" + next + "\"")
                + ",\"version\":9,\"aggregate\":{\"op\":\"" + op + "\",\"field\":\"" + field + "\",\"value\":" + value
                + ",\"values\":1}}";
    }

    record Unlimited(Path path) implements CollPath<RowTest.Account, Void>, CanList {
        @Override
        public ModelType<RowTest.Account> type() {
            return RowTest.ACCOUNT;
        }
    }

    private static final Unlimited ACCOUNTS = new Unlimited(Path.root("Account"));
    private static final DecimalField<RowTest.Account> AMOUNT = new DecimalField<>("amount", FieldType.decimal(18, 2));
    private static final IntegerField<RowTest.Account, Long> QTY = new IntegerField<>("qty", FieldType.INT64);
    private static final OrderedField<RowTest.Account, LocalDate> BOOKED = new OrderedField<>("booked", FieldType.DATE);

    @Test
    void aDecimalSumIsExactOverPagesAtOneVersion() throws Exception {
        Db db = db(
                page("sum", "amount", "\"0.10\"", "k2"),
                page("sum", "amount", "\"0.20\"", "k4"),
                page("sum", "amount", "null", null));
        assertEquals(
                new BigDecimal("0.30"), db.list(ACCOUNTS).limit(2).sum(AMOUNT).orElseThrow());
        assertEquals(3, asked.size());
        assertTrue(asked.get(0).contains("aggregate=sum:amount"), asked.get(0));
        assertFalse(asked.get(0).contains("as_of"), asked.get(0));
        assertTrue(asked.get(1).contains("as_of=9") && asked.get(1).contains("after=k2"), asked.get(1));
        assertTrue(asked.get(2).contains("as_of=9") && asked.get(2).contains("after=k4"), asked.get(2));
    }

    @Test
    void anIntegerSumIsABigIntegerAndNoValueIsEmpty() throws Exception {
        Db db = db(page("sum", "qty", "\"9223372036854775807\"", "k"), page("sum", "qty", "\"1\"", null));
        assertEquals(
                new BigInteger("9223372036854775808"),
                db.list(ACCOUNTS).sum(QTY).orElseThrow());
        Db none = db(page("sum", "qty", "null", null));
        assertTrue(none.list(ACCOUNTS).sum(QTY).isEmpty());
    }

    @Test
    void minAndMaxKeepTheFieldsOwnType() throws Exception {
        Db lo = db(page("min", "booked", "\"2026-03-01\"", "k"), page("min", "booked", "\"2026-02-01\"", null));
        assertEquals(LocalDate.of(2026, 2, 1), lo.list(ACCOUNTS).min(BOOKED).orElseThrow());
        server.stop(0);
        Db hi = db(page("max", "booked", "\"2026-02-01\"", "k"), page("max", "booked", "\"2026-03-01\"", null));
        assertEquals(LocalDate.of(2026, 3, 1), hi.list(ACCOUNTS).max(BOOKED).orElseThrow());
    }

    private static final OrderedField<RowTest.Account, String> NAME = new OrderedField<>("name", FieldType.string(8));

    /** The server orders text by UTF-8 bytes (code point order): U+E000 sorts before U+10000. */
    @Test
    void textMinAndMaxAcrossPagesFollowTheServersByteOrder() throws Exception {
        String bmp = "\"\uE000\"";
        String supplementary = "\"\uD800\uDC00\"";
        Db lo = db(page("min", "name", supplementary, "k"), page("min", "name", bmp, null));
        assertEquals("\uE000", lo.list(ACCOUNTS).min(NAME).orElseThrow());
        server.stop(0);
        Db lo2 = db(page("min", "name", bmp, "k"), page("min", "name", supplementary, null));
        assertEquals("\uE000", lo2.list(ACCOUNTS).min(NAME).orElseThrow());
        server.stop(0);
        Db hi = db(page("max", "name", bmp, "k"), page("max", "name", supplementary, null));
        assertEquals("\uD800\uDC00", hi.list(ACCOUNTS).max(NAME).orElseThrow());
        server.stop(0);
        Db hi2 = db(page("max", "name", supplementary, "k"), page("max", "name", bmp, null));
        assertEquals("\uD800\uDC00", hi2.list(ACCOUNTS).max(NAME).orElseThrow());
    }

    @Test
    void aNextThatDoesNotAdvanceIsAnError() throws Exception {
        Db db = db(page("sum", "qty", "1", "k"), page("sum", "qty", "1", "k"), page("sum", "qty", "1", "k"));
        Exception e = assertThrows(Exception.class, () -> db.list(ACCOUNTS).sum(QTY));
        assertTrue(e.getMessage().contains("did not advance"), e.getMessage());
        assertEquals(2, asked.size(), "stopped at the repeat, not read again: " + asked);
    }

    @Test
    void aMaskedFieldIsTheServers403() throws Exception {
        status = 403;
        Db db = db();
        var e = assertThrows(
                com.oliviadb.client.OliviaDbException.class,
                () -> db.list(ACCOUNTS).sum(AMOUNT));
        assertEquals(403, e.status());
    }
}
