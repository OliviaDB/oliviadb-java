// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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

    static final ModelType<Account> ACCOUNT = ModelType.<Account>of("Customer/Account", "sha256:aa")
            .key("number", FieldType.string(10))
            .field(1, "balance", FieldType.decimal(18, 2))
            .variant(2, "kind", FieldType.members("a", "A", "b", "B"), true)
            .caze(
                    "a",
                    Kind.A.class,
                    m -> new Kind.A(m.str("x")),
                    c -> c.field(3, "x_val", FieldType.string(4)).component("x"))
            .caze("b", Kind.B.class, m -> new Kind.B(), c -> {})
            .optional(5, "memo", FieldType.string(10))
            .build(m -> new Account(m.str("number"), m.decimal("balance"), m.req("kind", Kind.class)));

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
        @SuppressWarnings("deprecation") // still works
        Twin byPosition = Twin.at(2);
        assertEquals("~0a@2", Twin.ord("0a").suffix() + byPosition.suffix());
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

    record Customer4(String id, String name, String tier) {}

    /** Code generated for version 4: {@code tier} is optional and new. */
    static final ModelType<Customer4> CUSTOMER4 = ModelType.<Customer4>of("Customer", "sha256:v4")
            .key("id", FieldType.string(12))
            .field(1, "name", FieldType.string(80))
            .optional(2, "tier", FieldType.string(10))
            .build(m -> new Customer4(m.str("id"), m.str("name"), m.opt("tier", String.class)));

    @Test
    void anOptionalFieldAV3ServerLacksIsNullInCodeOfV4() throws Exception {
        // OliviaDB/oliviadb#316: the node was written with the v3 layout (no `tier`); it read as "".
        List<ModelType.Numbered> v3 = List.of(new ModelType.Numbered(1, "name", "string(80)"));
        JsonNode v = new ObjectMapper()
                .readTree("{\"type\": \"Customer\", \"layout\": \"sha256:v3\", \"key\": {\"id\": \"C1\"},"
                        + " \"fields\": {\"name\": \"Ann\"}}");
        Customer4 c = CUSTOMER4.decode(v, id -> id.equals("sha256:v3") ? v3 : null);
        assertEquals("Ann", c.name());
        assertNull(c.tier());
    }

    @Test
    void aNodeOfAnOlderLayoutIsReadByFieldNumber() throws Exception {
        // Written: balance under an older name, kind with one member less, a field the model lacks;
        // the model adds field 5 (spec/schema.md 4.5: a new required field reads as its type's default, a new optional
        // field as absent).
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
                        .readTree("{\"balance\": \"1.00\", \"kind\": \"a\", \"x_val\": \"y\", \"memo\": null}"),
                ACCOUNT.adapt(v, layouts).path("fields"));
        assertEquals(new BigDecimal("1.00"), ACCOUNT.decode(v, layouts).balance());
        // spec/sdk-dsl.md 1: a name under another number, and a server that never had the model's layout.
        SchemaMismatchException twice = assertThrows(
                SchemaMismatchException.class,
                () -> ACCOUNT.decode(
                        v,
                        id -> id.equals(v.path("layout").asText())
                                ? List.of(new ModelType.Numbered(9, "balance", "decimal(18,2)"))
                                : null));
        assertTrue(twice.getMessage().contains("numbers were given in two places"), twice.getMessage());
        // Unknown to the connection: a mismatch, never a guess.
        ObjectNode other = ((ObjectNode) v).deepCopy();
        other.put("layout", "sha256:other");
        assertThrows(SchemaMismatchException.class, () -> ACCOUNT.decode(other, layouts));
        // The error names the node, so that a listing that fails as a whole can be traced to it.
        ObjectNode located = other.deepCopy();
        located.put("path", "Customer/C1/Account/A2");
        SchemaMismatchException named =
                assertThrows(SchemaMismatchException.class, () -> ACCOUNT.decode(located, layouts));
        assertEquals("Customer/C1/Account/A2", named.nodePath());
        assertTrue(named.getMessage().startsWith("Customer/C1/Account/A2: "), named.getMessage());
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
    void olderEnumModelReadsKnownMembersAndIdentifiesAnUnknownMember() throws Exception {
        var model = ModelType.<FieldTypeTest.Status>of("Account", "sha256:old")
                .field(3, "status", FieldType.enumOf(FieldTypeTest.Status.class))
                .build(r -> r.req("status", FieldTypeTest.Status.class));
        var writer = List.of(new ModelType.Numbered(
                3,
                "status",
                "{\"enum\":[{\"name\":\"open\",\"value\":\"O\"},{\"name\":\"closed\",\"value\":\"C\"},"
                        + "{\"name\":\"frozen\",\"value\":\"F\"}]}"));
        ObjectNode v = (ObjectNode)
                new ObjectMapper()
                        .readTree(
                                "{\"type\":\"Account\",\"path\":\"Account/A-1\",\"layout\":\"sha256:new\",\"fields\":{\"status\":\"open\"}}");
        assertEquals(FieldTypeTest.Status.OPEN, model.decode(v, id -> writer));
        ((ObjectNode) v.get("fields")).put("status", "frozen");
        // Core issue 85 (spec/schema.md): a node that holds a member the code lacks is a
        // SchemaMismatch naming the field and the member.
        SchemaMismatchException e = assertThrows(SchemaMismatchException.class, () -> model.decode(v, id -> writer));
        assertTrue(e.getMessage().contains("status (field 3)"), e.getMessage());
        assertTrue(e.getMessage().contains("frozen"), e.getMessage());
        assertTrue(e.getMessage().contains("regenerate"), e.getMessage());
    }

    @Test
    void codeAVersionBehindReadsNodesOfAWidenedEnum() throws Exception {
        // Core issue 85: `schema plan` called the change "enum widened"; the model has one member
        // less than the layout the nodes were written with.
        List<ModelType.Numbered> written = List.of(
                new ModelType.Numbered(1, "balance", "decimal(18,2)"),
                new ModelType.Numbered(
                        2,
                        "kind",
                        "{\"enum\":[{\"name\":\"a\",\"value\":\"A\"},{\"name\":\"b\",\"value\":\"B\"},{\"name\":\"frozen\",\"value\":\"F\"}]}"),
                new ModelType.Numbered(3, "x_val", "string(4)"));
        java.util.function.Function<String, List<ModelType.Numbered>> layouts =
                id -> id.equals("sha256:new") ? written : null;
        ObjectMapper om = new ObjectMapper();
        // A node that holds a member the code has reads, as a node with a new member does not.
        JsonNode ok = om.readTree("{\"type\": \"Account\", \"layout\": \"sha256:new\", \"key\": {\"number\": \"1\"},"
                + " \"fields\": {\"balance\": \"1.00\", \"kind\": \"b\"}}");
        assertEquals(new Account("1", new BigDecimal("1.00"), new Kind.B()), ACCOUNT.decode(ok, layouts));
        JsonNode frozen =
                om.readTree("{\"type\": \"Account\", \"layout\": \"sha256:new\", \"key\": {\"number\": \"2\"},"
                        + " \"fields\": {\"balance\": \"1.00\", \"kind\": \"frozen\"}}");
        SchemaMismatchException e = assertThrows(SchemaMismatchException.class, () -> ACCOUNT.decode(frozen, layouts));
        assertTrue(e.getMessage().contains("kind (field 2)") && e.getMessage().contains("frozen"), e.getMessage());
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
        // An enum one side widens is compatible both ways (new code reads an older node, code a
        // version behind a newer one); an enum whose members differ is not.
        assertTrue(ModelType.compatible(e1, e2) && ModelType.compatible(e2, e1));
        String e3 = "{\"enum\":[{\"name\":\"open\",\"value\":\"X\"}]}";
        assertTrue(!ModelType.compatible(e1, e3) && !ModelType.compatible(e3, e1));
        assertFalse(ModelType.compatible(e2, e1.replace("\"O\"", "\"X\"")));
        assertFalse(ModelType.compatible(e2, e1.replace("\"open\"", "\"opened\"")));
        assertTrue(!ModelType.compatible("string(80)", "string(120)") && !ModelType.compatible("int32", "int64"));
    }

    record Entry(Instant posted, int seq, BigDecimal amount) {}

    record EntryColl(Path path) implements CollPath<Entry, Entry> {
        @Override
        public ModelType<Entry> type() {
            // The key parts keep the order they were declared in (the path joins them so).
            return ModelType.<Entry>of("Customer/Account/Entry", "sha256:bb")
                    .key("seq", FieldType.INT32)
                    .key("posted", FieldType.TIMESTAMP)
                    .field(1, "amount", FieldType.decimal(18, 2))
                    .build(m -> new Entry(m.timestamp("posted"), m.int32("seq"), m.decimal("amount")));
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
