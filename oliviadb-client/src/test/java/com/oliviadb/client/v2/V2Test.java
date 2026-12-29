// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.v2;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.oliviadb.client.v2.Retry.AttemptFailed;
import com.oliviadb.client.v2.Retry.Failure;
import com.oliviadb.client.v2.Retry.Kind;
import com.oliviadb.client.v2.Retry.Reason;
import com.oliviadb.client.v2.Retry.RetryException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The v2 facade (design sdk-0.6). Expected values are worked out by hand: RFC 3986 2.1 and 2.3 for
 * key text, u64 max 18446744073709551615 for versions, the decimal arithmetic by hand, and the
 * retry design 9.4 for the controller.
 */
class V2Test {
    private static final ObjectMapper M = new ObjectMapper();

    @Test
    void aVersionIsCanonicalUnsignedAndLossless() throws Exception {
        assertEquals(
                "18446744073709551615", Version.parse("18446744073709551615").toString());
        for (var bad : new String[] {"18446744073709551616", "01", "-1", "", "1.0", " 1"}) {
            assertThrows(WireException.class, () -> Version.parse(bad), bad);
        }
        var j = M.readTree(
                "{\"version\": 9007199254740993, \"max\": 18446744073709551615, \"f\": 1.5, \"big\": 18446744073709551616}");
        assertEquals("9007199254740993", Version.member(j, "version").toString());
        assertEquals("18446744073709551615", Version.member(j, "max").toString());
        assertThrows(WireException.class, () -> Version.member(j, "f"));
        assertThrows(WireException.class, () -> Version.member(j, "big"));
        assertThrows(WireException.class, () -> Version.member(j, "absent"));
        // Unsigned order: 2^63 is above 2^63 - 1 although its bits are negative as a long.
        assertTrue(Version.parse("9223372036854775808").compareTo(Version.parse("9223372036854775807")) > 0);
        assertEquals(Version.parse("2"), Version.parse("2"));
        assertEquals(Version.parse("2").hashCode(), Version.parse("2").hashCode());
    }

    @Test
    void decimalsAreExactAndCompareByValue() {
        assertTrue(Decimals.eq(Decimals.parse("1.0"), Decimals.parse("1.00")));
        assertEquals(Decimals.hashKey(Decimals.parse("1.0")), Decimals.hashKey(Decimals.parse("1.00")));
        assertEquals("1.00", Decimals.parse("1.00").toPlainString());
        assertEquals("0.00", Decimals.parse("-0.00").toPlainString());
        assertEquals(
                "9.75",
                Decimals.sub(Decimals.parse("10.5"), Decimals.parse("0.75")).toPlainString());
        assertEquals(
                "-3.00",
                Decimals.mul(Decimals.parse("1.5"), Decimals.parse("-2.0")).toPlainString());
        assertEquals(
                "2",
                Decimals.rescale(new BigDecimal("2.5"), 0, RoundingMode.HALF_EVEN)
                        .toPlainString());
        assertEquals(
                "4",
                Decimals.rescale(new BigDecimal("3.5"), 0, RoundingMode.HALF_EVEN)
                        .toPlainString());
        assertEquals(
                "-3",
                Decimals.rescale(new BigDecimal("-2.5"), 0, RoundingMode.HALF_UP)
                        .toPlainString());
        assertEquals("1.500", Decimals.rescale(new BigDecimal("1.5"), 3, null).toPlainString());
        assertEquals("1", Decimals.rescale(new BigDecimal("1.00"), 0, null).toPlainString());
        assertThrows(WireException.class, () -> Decimals.rescale(new BigDecimal("1.5"), 0, null));
        assertThrows(WireException.class, () -> Decimals.parse("1e5"));
        var nines = "9".repeat(63);
        assertEquals(nines, Decimals.parse(nines).toPlainString());
        assertThrows(WireException.class, () -> Decimals.parse("9".repeat(64)));
        assertThrows(WireException.class, () -> Decimals.add(Decimals.parse(nines), BigDecimal.ONE));
        assertEquals(
                "12345678901234567890123456789012345678901.50",
                Decimals.parse("12345678901234567890123456789012345678901.50").toPlainString());
    }

    @Test
    void keyTextVectors() {
        String[][] v = {
            {"C1", "C1"},
            {"a/b", "a%2Fb"},
            {"%2F", "%252F"},
            {"a,b", "a%2Cb"},
            {"a b", "a%20b"},
            {"*", "%2A"},
            {"~x", "%7Ex"},
            {"$s", "%24s"},
            {"é", "%C3%A9"},
            {"a-b_c.d", "a-b_c.d"},
            {"a:b", "a:b"},
        };
        for (var p : v) {
            assertEquals(p[1], KeyText.encodePart(p[0]));
            assertEquals(p[0], KeyText.decodePart(p[1]));
        }
        var t = KeyText.encode(List.of(List.of("C1"), List.of("2024", "a/b")));
        assertEquals("C1/2024,a%2Fb", t);
        assertEquals(List.of(List.of("C1"), List.of("2024", "a/b")), KeyText.parse(t));
        assertNotEquals(
                KeyText.encode(List.of(List.of("P1"), List.of("1"))),
                KeyText.encode(List.of(List.of("P2"), List.of("1"))));
        for (var bad : new String[] {"a%2fb", "%41", "100%", "%G0", "*", "~", "a b", "é", "%FF"}) {
            assertThrows(WireException.class, () -> KeyText.decodePart(bad), bad);
        }
        assertThrows(WireException.class, () -> KeyText.parse(""));
        assertEquals(List.of(List.of("a"), List.of(""), List.of("b")), KeyText.parse("a//b"));
    }

    private static final class Fake implements Retry.Clock {
        Duration t = Duration.ZERO;

        @Override
        public Duration now() {
            return t;
        }

        @Override
        public void sleep(Duration d) {
            t = t.plus(d);
        }
    }

    private static AttemptFailed fail(Failure k, Duration after) {
        return new AttemptFailed(k, new RuntimeException(k.name()), after);
    }

    @Test
    void theRetryControllerCountsEverySendAndNeverReplaysAnUnknownWrite() throws Exception {
        var sends = new ArrayList<Integer>();
        var e1 = assertThrows(
                RetryException.class,
                () -> Retry.run(Kind.READ, Retry.Budget.SINGLE, new Fake(), null, new Retry.Stats(), a -> {
                    sends.add(a.number());
                    throw fail(Failure.UNSENT, null);
                }));
        assertEquals(Reason.EXHAUSTED, e1.reason());
        assertEquals(List.of(1), sends);
        sends.clear();
        var e2 = assertThrows(
                RetryException.class,
                () -> Retry.run(Kind.WRITE, Retry.Budget.background(), new Fake(), null, new Retry.Stats(), a -> {
                    sends.add(a.number());
                    throw fail(Failure.LOST, null);
                }));
        assertEquals(Reason.OUTCOME_UNKNOWN, e2.reason());
        assertEquals(List.of(1), sends);
        var stats = new Retry.Stats();
        int r = Retry.run(Kind.READ, Retry.Budget.background(), new Fake(), null, stats, a -> {
            if (a.number() < 3) {
                throw fail(Failure.LOST, null);
            }
            return a.number();
        });
        assertEquals(3, r);
        assertEquals(2, stats.retries);
        assertEquals(Duration.ofMillis(150), stats.waited);
        var waits = new ArrayList<Duration>();
        Retry.run(Kind.WRITE, Retry.Budget.background(), new Fake(), waits::add, new Retry.Stats(), a -> {
            if (a.number() < 2) {
                throw fail(Failure.REFUSED, Duration.ofMillis(700));
            }
            return 0;
        });
        assertEquals(List.of(Duration.ofMillis(700)), waits);
        var e3 = assertThrows(
                RetryException.class,
                () -> Retry.run(Kind.WRITE, Retry.Budget.background(), new Fake(), null, new Retry.Stats(), a -> {
                    throw fail(Failure.REFUSED, Duration.ofSeconds(20));
                }));
        assertEquals(Reason.RATE_LIMITED, e3.reason());
        assertEquals(Duration.ofSeconds(20), e3.retryAfter());
        sends.clear();
        assertThrows(
                RetryException.class,
                () -> Retry.run(
                        Kind.READ, new Retry.Budget(Duration.ofDays(1), 5), new Fake(), null, new Retry.Stats(), a -> {
                            sends.add(a.number());
                            throw fail(Failure.UNSENT, null);
                        }));
        assertEquals(List.of(1, 2, 3, 4, 5), sends);
        var e4 = assertThrows(
                RetryException.class,
                () -> Retry.run(Kind.READ, Retry.Budget.background(), new Fake(), null, new Retry.Stats(), a -> {
                    throw fail(Failure.FAILED, null);
                }));
        assertEquals(Reason.FAILED, e4.reason());
    }

    @Test
    void wireForms() throws Exception {
        var u64 = Codecs.u64();
        assertEquals(
                "\"9007199254740993\"",
                u64.encode(new java.math.BigInteger("9007199254740993")).toString());
        assertEquals("7", u64.encode(java.math.BigInteger.valueOf(7)).toString());
        assertEquals(new java.math.BigInteger("9007199254740993"), u64.decode(M.readTree("\"9007199254740993\"")));
        assertThrows(WireException.class, () -> Codecs.intRange(8, false).decode(M.readTree("300")));
        assertEquals(-5L, Codecs.intRange(32, true).decode(M.readTree("-5")));
        assertThrows(WireException.class, () -> Codecs.DECIMAL.decode(M.readTree("1.5")));
        assertEquals(
                "\"1.50\"",
                Codecs.DECIMAL
                        .encode(Codecs.DECIMAL.decode(M.readTree("\"1.50\"")))
                        .toString());
        var f = M.readTree("{\"a\": null, \"b\": \"x\"}");
        assertTrue(Codecs.field(f, "a", Codecs.STRING).isEmpty());
        assertTrue(Codecs.field(f, "c", Codecs.STRING).isEmpty());
        assertEquals("x", Codecs.required(f, "b", Codecs.STRING));
        assertTrue(assertThrows(WireException.class, () -> Codecs.required(f, "a", Codecs.STRING))
                .getMessage()
                .contains("missing"));
        var m = Codecs.MASKED.decode(M.readTree("\"***-**-1234\""));
        assertEquals("***-**-1234", m.display());
        assertThrows(WireException.class, () -> Codecs.MASKED.encode(m));
        assertArrayEquals(new byte[] {0, (byte) 255}, Codecs.BYTES.decode(M.readTree("\"00ff\"")));
        assertThrows(WireException.class, () -> Codecs.oneOf(List.of("a", "b")).decode(M.readTree("\"c\"")));
        assertThrows(WireException.class, () -> Codecs.DATE.decode(M.readTree("\"2026-02-31\"")));
        var t = Codecs.TIMESTAMP.decode(M.readTree("\"2026-12-16t12:00:00+02:00\""));
        assertEquals(
                "\"2026-12-16T10:00:00.000000Z\"", Codecs.TIMESTAMP.encode(t).toString());
        assertTrue(new Reported.Value<>(3).asValue().isPresent());
        assertTrue(new Reported.Omitted<Integer>().asValue().isEmpty());
    }

    @Test
    void aFindReadsHitsWithAndWithoutARoot() throws Exception {
        var f = new Find<String>(
                "Customer/Card",
                List.of("pan"),
                List.of("4111"),
                n -> n.get("key").get("id").asText());
        var a = f.answer(M.readTree("{\"index\":\"card_by_pan\",\"next\":\"ab\",\"results\":["
                + "{\"path\":\"Customer/C1/Card/1\",\"record\":\"Customer/C1\",\"root\":{\"key\":{\"id\":\"C1\"},\"fields\":{}}},"
                + "{\"path\":\"Customer/C2/Card/1\",\"record\":\"Customer/C2\"}]}"));
        assertEquals("card_by_pan", a.index());
        assertEquals("ab", a.next());
        assertEquals("C1", a.hits().get(0).root());
        assertNull(a.hits().get(1).root());
        assertEquals("Customer/C2/Card/1", a.hits().get(1).path());
        var e = assertThrows(WireException.class, () -> f.answer(M.readTree("{\"index\":\"x\"}")));
        assertTrue(e.getMessage().contains("results"), e.getMessage());
        assertThrows(WireException.class, () -> new Find<String>("T", List.of("a", "b"), List.of("1"), n -> ""));
    }

    @Test
    void aFindReadsCanonicalV2Shape() throws Exception {
        // OliviaDB/oliviadb#565, server shape.rs (GET /v1/find/<type>?shape=v2): items[] with node.
        var f = new Find<String>(
                "Customer/Card",
                List.of("pan"),
                List.of("4111"),
                n -> n.get("key").get("id").asText());
        var a = f.answer(M.readTree("{\"index\":\"card_by_pan\",\"next\":\"ab\",\"items\":["
                + "{\"path\":\"Customer/C1/Card/1\",\"record\":\"Customer/C1\",\"node\":{\"key\":{\"id\":\"C1\"},\"fields\":{}}},"
                + "{\"path\":\"Customer/C2/Card/1\",\"record\":\"Customer/C2\"}]}"));
        assertEquals("card_by_pan", a.index());
        assertEquals("ab", a.next());
        assertEquals("C1", a.hits().get(0).root());
        assertNull(a.hits().get(1).root());
        assertEquals("Customer/C2/Card/1", a.hits().get(1).path());
    }

    /** OliviaDB/oliviadb#357. */
    @Test
    void maskedPrintsAndSerialisesAsTheTextSent() throws Exception {
        var m = new Masked("***-**-1234");
        assertEquals("***-**-1234", m.toString());
        assertEquals("\"***-**-1234\"", new ObjectMapper().writeValueAsString(m));
        assertEquals(new Masked("***-**-1234"), m);
        assertNotEquals("***-**-1234", (Object) m);
    }
}
