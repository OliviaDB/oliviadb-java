// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The typed layer's runtime without a server: values as the network API writes them
 * (docs/network-api.md, "Values"), paths as spec/path-keys.md encodes them, and decoding by the
 * tables generated code gives (a layout other than the generated one is read by field number, a conflicting one is
 * SchemaMismatchException; a
 * field the answer does not show is a DecodeException naming it, never a default). The typed code
 * against a live server is tested in the core (tests/codegen_java.rs).
 */
class DslTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final JsonNodeFactory F_ = JsonNodeFactory.instance;

    sealed interface Kind extends Case permits Kind.A, Kind.B {
        record A(String x) implements Kind {
            @Override
            public String member() {
                return "a";
            }
        }

        record B() implements Kind {
            @Override
            public String member() {
                return "b";
            }
        }
    }

    record Account(String number, BigDecimal balance, Kind kind) {}

    static final F KIND = new F(
            "kind",
            Values.STR,
            true,
            Map.of(
                    "a",
                    new F.CaseType(
                            Kind.A.class,
                            Map.of("x", F.of("x_val", Values.STR, true)),
                            m -> new Kind.A((String) m.get("x"))),
                    "b",
                    new F.CaseType(Kind.B.class, Map.of(), m -> new Kind.B())));
    static final ModelType<Account> ACCOUNT = new ModelType<>(
            "Customer/Account",
            "sha256:aa",
            List.of(
                    new ModelType.Numbered(1, "balance", "decimal(18,2)"),
                    new ModelType.Numbered(
                            2,
                            "kind",
                            "{\"enum\":[{\"name\":\"a\",\"value\":\"A\"},{\"name\":\"b\",\"value\":\"B\"}]}"),
                    new ModelType.Numbered(3, "x_val", "string(4)"),
                    new ModelType.Numbered(5, "memo", "string(10)")),
            Map.of("number", F.of("number", Values.STR, true)),
            false,
            Map.of("balance", F.of("balance", Values.DECIMAL, true), "kind", KIND),
            Map.of(),
            Map.of("balance", F.of("balance", Values.DECIMAL, true), "kind", KIND),
            List.of("balance", "kind"),
            m -> new Account((String) m.get("number"), (BigDecimal) m.get("balance"), (Kind) m.get("kind")));

    @Test
    void valuesAsTheNetworkApiWritesThem() {
        assertEquals(new BigDecimal("-12.50"), Values.DECIMAL.apply(F_.textNode("-12.50")));
        assertEquals("-12.50", Values.toJson(new BigDecimal("-12.50")).textValue());
        assertEquals("100", Values.toJson(new BigDecimal("1E+2")).textValue());
        assertNull(Values.DECIMAL.apply(F_.textNode("****")));
        assertEquals(LocalDate.of(2000, 3, 1), Values.DATE.apply(F_.textNode("2000-03-01")));
        Instant t = (Instant) Values.TIMESTAMP.apply(F_.textNode("1970-01-02T00:00:01.5Z"));
        assertEquals(Instant.ofEpochSecond(86401, 500_000_000), t);
        assertEquals("1970-01-02T00:00:01.500000Z", Values.toJson(t).textValue());
        assertEquals("9007199254740992", Values.toJson(1L << 53).textValue());
        assertEquals(42, Values.INT32.apply(F_.textNode("42")));
        assertNull(Values.INT32.apply(F_.numberNode(1L << 40)));
    }

    @Test
    void pathsEncodeKeyParts() {
        // spec/path-keys.md: parts percent-encoded and joined by ","; "~" then the ordinal.
        Path p = Path.root("Customer").key("C 4/x").child("Txn").key(Instant.parse("2026-01-02T03:04:05Z"), 1);
        assertEquals("Customer/C%204%2Fx/Txn/2026-01-02T03:04:05.000000Z,1", p.text());
        assertEquals(
                "Customer/C1/Note/~02",
                Path.root("Customer")
                        .key("C1")
                        .child("Note")
                        .level("")
                        .ordinal("02")
                        .text());
        assertEquals("~0a@2", Twin.ord("0a").suffix() + Twin.at(2).suffix());
    }

    @Test
    void layoutsAndMissingFields() throws Exception {
        JsonNode v = JSON.readTree("{\"type\":\"Account\",\"layout\":\"sha256:aa\",\"key\":{\"number\":\"1\"},"
                + "\"fields\":{\"balance\":\"1.00\",\"kind\":\"a\",\"x_val\":\"y\"}}");
        assertEquals(new Account("1", new BigDecimal("1.00"), new Kind.A("y")), ACCOUNT.decode(v));
        ObjectNode other = v.deepCopy();
        other.put("layout", "sha256:bb");
        assertThrows(SchemaMismatchException.class, () -> ACCOUNT.decode(other));
        ObjectNode missing = v.deepCopy();
        missing.set("fields", F_.objectNode().put("kind", "b"));
        DecodeException e = assertThrows(DecodeException.class, () -> ACCOUNT.decode(missing));
        assertTrue(e.getMessage().contains("Account.balance"), e.getMessage());
        // A masked value is not of the field's type.
        ObjectNode masked = v.deepCopy();
        ((ObjectNode) masked.get("fields")).put("balance", "****");
        assertThrows(DecodeException.class, () -> ACCOUNT.decode(masked));
    }

    @Test
    void aPatchWritesADiscriminatorWithItsCase() {
        ObjectNode out = ModelType.encode(
                ACCOUNT.decl(), Map.of("kind", new Kind.A("z"), "balance", new BigDecimal("2.5")), F_.objectNode());
        assertEquals(F_.objectNode().put("kind", "a").put("x_val", "z").put("balance", "2.5"), out);
    }

    @Test
    void aChangeRecordDecodesEachSide() throws Exception {
        // docs/network-api.md, "Change stream": before and after are the node's fields, the record
        // names its type, node key and layout.
        JsonNode v = JSON.readTree("{\"key\":\"k1\",\"position\":\"agg_7\",\"path\":\"Customer/C1/Account/A1\","
                + "\"type\":\"Account\",\"op\":\"replace\",\"version\":7,\"node_key\":{\"number\":\"A1\"},"
                + "\"before\":{\"balance\":\"1.00\",\"kind\":\"b\"},\"after\":{\"balance\":\"2.00\",\"kind\":\"b\"},"
                + "\"layout\":\"sha256:aa\"}");
        Map<String, ModelType<? extends Account>> types = Map.of("Account", ACCOUNT);
        Change<Account> c = Change.of(v, types);
        assertEquals("replace", c.op());
        assertEquals(new Account("A1", new BigDecimal("1.00"), new Kind.B()), c.before());
        assertEquals(new Account("A1", new BigDecimal("2.00"), new Kind.B()), c.after());
        ObjectNode d = v.deepCopy();
        d.put("op", "delete");
        d.remove("after");
        assertNull(Change.of(d, types).after());
        ObjectNode other = v.deepCopy();
        other.put("type", "Card");
        assertThrows(DecodeException.class, () -> Change.of(other, types));
    }

    @Test
    void aNodeOfAnOlderLayoutIsReadByFieldNumber() throws Exception {
        // Written: balance under an older name, kind with one member less, a field the model lacks;
        // the model adds field 5 (spec/schema.md 4.5: a new field reads as its type's default).
        List<ModelType.Numbered> written = List.of(
                new ModelType.Numbered(1, "bal", "decimal(18,2)"),
                new ModelType.Numbered(2, "kind", "{\"enum\":[{\"name\":\"a\",\"value\":\"A\"}]}"),
                new ModelType.Numbered(3, "x_val", "string(4)"),
                new ModelType.Numbered(4, "gone", "text"));
        JsonNode v = new ObjectMapper()
                .readTree("{\"type\": \"Account\", \"layout\": \"sha256:old\", \"key\": {\"number\": \"1\"},"
                        + " \"fields\": {\"bal\": \"1.00\", \"kind\": \"a\", \"x_val\": \"y\", \"gone\": \"z\"}}");
        java.util.function.Function<String, List<ModelType.Numbered>> layouts =
                id -> id.equals("sha256:old") ? written : null;
        assertEquals(
                new ObjectMapper()
                        .readTree("{\"balance\": \"1.00\", \"kind\": \"a\", \"x_val\": \"y\", \"memo\": \"\"}"),
                ACCOUNT.adapt(v, layouts).path("fields"));
        assertEquals(new BigDecimal("1.00"), ACCOUNT.decode(v, layouts).balance());
        // Unknown to the connection: a mismatch, never a guess.
        ObjectNode other = ((ObjectNode) v).deepCopy();
        other.put("layout", "sha256:other");
        assertThrows(SchemaMismatchException.class, () -> ACCOUNT.decode(other, layouts));
        SchemaMismatchException e = assertThrows(
                SchemaMismatchException.class,
                () -> ACCOUNT.decode(v, id -> List.of(new ModelType.Numbered(1, "balance", "decimal(18,3)"))));
        assertTrue(
                e.getMessage().contains("balance (field 1)")
                        && e.getMessage().contains("decimal(18,3)")
                        && e.getMessage().contains("decimal(18,2)"),
                e.getMessage());
    }

    @Test
    void defaultsAndCompatibleTypes() {
        assertEquals("0.00", ModelType.defaultOf("decimal(18,2)").textValue());
        assertEquals("0", ModelType.defaultOf("decimal(5,0)").textValue());
        assertEquals(0, ModelType.defaultOf("int32").intValue());
        assertEquals("0000", ModelType.defaultOf("bytes(2)").textValue());
        assertEquals(
                "1970-01-01T00:00:00.000000Z", ModelType.defaultOf("timestamp").textValue());
        String e1 = "{\"enum\":[{\"name\":\"open\",\"value\":\"O\"}]}";
        String e2 = "{\"enum\":[{\"name\":\"open\",\"value\":\"O\"},{\"name\":\"closed\",\"value\":\"C\"}]}";
        assertEquals("open", ModelType.defaultOf(e2).textValue());
        // Widening an enum is compatible, narrowing is not.
        assertTrue(ModelType.compatible(e1, e2) && !ModelType.compatible(e2, e1));
        assertTrue(!ModelType.compatible("string(80)", "string(120)") && !ModelType.compatible("int32", "int64"));
    }

    record Entry(Instant posted, int seq, BigDecimal amount) {}

    record EntryColl(Path path) implements CollPath<Entry, Entry> {
        @Override
        public ModelType<Entry> type() {
            // The key table in the order opposite to the declared one: a Map.ofEntries in
            // generated code iterates in either order, depending on the JVM run.
            Map<String, F> key = new LinkedHashMap<>();
            key.put("seq", F.of("seq", Values.INT32, true));
            key.put("posted", F.of("posted", Values.TIMESTAMP, true));
            Map<String, F> decl = Map.of("amount", F.of("amount", Values.DECIMAL, true));
            return new ModelType<>(
                    "Customer/Account/Entry",
                    "sha256:bb",
                    List.of(new ModelType.Numbered(1, "amount", "decimal(18,2)")),
                    key,
                    false,
                    decl,
                    Map.of(),
                    decl,
                    List.of("amount"),
                    m -> new Entry((Instant) m.get("posted"), (Integer) m.get("seq"), (BigDecimal) m.get("amount")));
        }
    }

    @Test
    void anInsertsLevelIsTheKeyPartsInTheirDeclaredOrder() {
        // spec/path-keys.md, "Composite keys": the parts in the declared order,
        // [posted: timestamp desc, seq: int32] here; the timestamp as docs/network-api.md writes it.
        Path coll = Path.root("Customer").key("C1").child("Account").key("1001").child("Entry");
        Instant posted = Instant.parse("2026-12-01T10:00:00Z");
        Db.InsertOp op = Db.insertOp(new EntryColl(coll), new Entry(posted, 1, new BigDecimal("-12.50")), null);
        assertEquals(coll.key(posted, 1).text(), op.path().text());
        assertTrue(
                op.path().text().endsWith("/2026-12-01T10:00:00.000000Z,1"),
                op.path().text());
        assertEquals("-12.50", op.body().path("fields").path("amount").textValue());
    }
}
