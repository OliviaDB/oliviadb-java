// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.kafka.connect;

import static com.oliviadb.kafka.connect.Fixtures.props;
import static com.oliviadb.kafka.connect.Fixtures.rec;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.Date;
import java.util.List;
import java.util.Map;
import org.apache.kafka.common.config.ConfigException;
import org.apache.kafka.connect.data.Decimal;
import org.apache.kafka.connect.data.Schema;
import org.apache.kafka.connect.data.SchemaBuilder;
import org.apache.kafka.connect.data.Struct;
import org.apache.kafka.connect.data.Timestamp;
import org.apache.kafka.connect.errors.DataException;
import org.apache.kafka.connect.sink.SinkRecord;
import org.junit.jupiter.api.Test;

/** The path encoding is OliviaDB's (RFC 3986, {@code ~} encoded: network-api.md, "Native aggregates"). */
class RecordMapperTest {
    private static RecordMapper mapper(String... kv) {
        return new RecordMapper(new OliviaDbSinkConfig(props(kv)));
    }

    @Test
    void pathFromKeyAndValueAndCopyOfEveryField() {
        var m = mapper("oliviadb.path", "Customer/{key}/Order/{value.no}", "oliviadb.fields.exclude", "no");
        var w = m.map(rec("orders", 1, "C 1", Map.of("no", 7, "total", "19.90")));
        assertEquals("/v1/aggregates/Customer/C%201/Order/7", w.path());
        assertEquals(Map.of("total", "19.90"), w.fields());
    }

    @Test
    void fieldMappingRenamesAndReachesIntoKeyAndNestedValues() {
        var m = mapper(
                "oliviadb.path",
                "Customer/{key.id}",
                "oliviadb.fields",
                "name=value.person.full_name, branch=value.branch,src=key.id");
        var w = m.map(rec(
                "t", 1, Map.of("id", "C9"), Map.of("person", Map.of("full_name", "Ada"), "branch", "N", "ignored", 1)));
        assertEquals("/v1/aggregates/Customer/C9", w.path());
        assertEquals(List.of("name", "branch", "src"), List.copyOf(w.fields().keySet()));
        assertEquals("Ada", w.fields().get("name"));
        assertEquals("C9", w.fields().get("src"));
    }

    @Test
    void aTopicHasItsOwnTemplate() {
        var m = mapper("oliviadb.path", "Customer/{key}", "oliviadb.topic.orders.path", "Order/{key}");
        assertEquals(
                "/v1/aggregates/Order/o1",
                m.map(rec("orders", 1, "o1", Map.of("a", 1))).path());
        assertEquals(
                "/v1/aggregates/Customer/o1",
                m.map(rec("customers", 1, "o1", Map.of("a", 1))).path());
    }

    @Test
    void tildeAndSlashInAKeyAreEncodedAsOneKeyPart() {
        var w = mapper("oliviadb.path", "Customer/{key}").map(rec("t", 1, "a/b~c", Map.of("x", 1)));
        assertEquals("/v1/aggregates/Customer/a%2Fb%7Ec", w.path());
    }

    @Test
    void connectLogicalTypesBecomeTheTextOliviaDbTakes() {
        Schema s = SchemaBuilder.struct()
                .field("total", Decimal.schema(2))
                .field("placed", Timestamp.SCHEMA)
                .field("n", Schema.INT32_SCHEMA)
                .field("tags", SchemaBuilder.array(Schema.STRING_SCHEMA))
                .field("raw", Schema.BYTES_SCHEMA)
                .build();
        Struct v = new Struct(s)
                .put("total", new BigDecimal("19.90"))
                .put("placed", new Date(1_772_359_200_000L))
                .put("n", 5)
                .put("tags", List.of("a"))
                .put("raw", new byte[] {1, 2});
        var r = new SinkRecord("t", 0, Schema.STRING_SCHEMA, "k", s, v, 3);
        var w = mapper("oliviadb.path", "X/{key}").map(r);
        assertEquals("19.90", w.fields().get("total"));
        assertEquals("2026-03-01T10:00:00Z", w.fields().get("placed"));
        assertEquals(5, w.fields().get("n"));
        assertEquals(List.of("a"), w.fields().get("tags"));
        assertEquals("AQI=", w.fields().get("raw"));
    }

    @Test
    void tombstoneAndDeleteMarkerDelete() {
        var m = mapper("oliviadb.path", "C/{key}", "oliviadb.delete.field", "op", "oliviadb.delete.value", "d");
        assertTrue(m.map(rec("t", 1, "k", null)).delete());
        assertTrue(m.map(rec("t", 2, "k", Map.of("op", "d", "x", 1))).delete());
        assertEquals(
                Map.of("op", "u", "x", 1),
                m.map(rec("t", 3, "k", Map.of("op", "u", "x", 1))).fields());
        var keep = mapper("oliviadb.path", "C/{key}", "oliviadb.delete.on.null", "false");
        assertTrue(assertThrows(DataException.class, () -> keep.map(rec("t", 4, "k", null)))
                .getMessage()
                .contains("t-0@4"));
    }

    /** OliviaDB/oliviadb#686: a tombstone with a path from the value says why it cannot be applied. */
    @Test
    void aTombstoneWithAValuePathNamesTheCauseAndTheKeyTemplate() {
        var m = mapper("oliviadb.path", "Order/{value.no}");
        String msg = assertThrows(DataException.class, () -> m.map(rec("t", 7, "k", null)))
                .getMessage();
        assertTrue(msg.contains("tombstone") && msg.contains("t-0@7") && msg.contains("{key}"), msg);
        var c = new OliviaDbSinkConfig(props("oliviadb.path", "Order/{value.no}", "oliviadb.topic.x.path", "O/{key}"));
        assertEquals(List.of("Order/{value.no}"), c.templatesNeedingValue());
        assertTrue(new OliviaDbSinkConfig(props("oliviadb.path", "Order/{key}"))
                .templatesNeedingValue()
                .isEmpty());
    }

    @Test
    void aMissingOrNonScalarPlaceholderIsAnErrorNamingTheRecord() {
        var m = mapper("oliviadb.path", "C/{value.id}");
        assertTrue(assertThrows(DataException.class, () -> m.map(rec("t", 5, "k", Map.of("x", 1))))
                .getMessage()
                .contains("{value.id}"));
        assertTrue(assertThrows(DataException.class, () -> m.map(rec("t", 5, "k", Map.of("id", Map.of()))))
                .getMessage()
                .contains("not a scalar"));
        assertTrue(assertThrows(DataException.class, () -> m.map(rec("t", 5, "k", "text")))
                .getMessage()
                .contains("t-0@5"));
    }

    @Test
    void badConfigurationIsRefusedByName() {
        assertThrows(ConfigException.class, () -> new OliviaDbSinkConfig(props()));
        assertThrows(
                ConfigException.class,
                () -> new OliviaDbSinkConfig(props("oliviadb.path", "C/{key}", "oliviadb.fields", "a=other.x")));
        assertThrows(
                ConfigException.class,
                () -> new OliviaDbSinkConfig(props("oliviadb.path", "C/{key}", "oliviadb.fields", "a,a")));
        assertThrows(
                ConfigException.class,
                () -> new OliviaDbSinkConfig(props("oliviadb.path", "C/{key}", "oliviadb.delete.field", "op")));
        assertNull(new OliviaDbSinkConfig(props("oliviadb.path", "C/{key}")).apiKey());
    }
}
