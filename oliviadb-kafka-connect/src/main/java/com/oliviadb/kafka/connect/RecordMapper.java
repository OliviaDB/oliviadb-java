// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.kafka.connect;

import com.oliviadb.client.v2.KeyText;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.kafka.connect.data.Field;
import org.apache.kafka.connect.data.Schema;
import org.apache.kafka.connect.data.Struct;
import org.apache.kafka.connect.errors.DataException;
import org.apache.kafka.connect.sink.SinkRecord;

/**
 * Turns a record into the write it stands for: the node's path from the path template, and
 * either the whole node's fields (an upsert, {@code PUT}) or a delete. Pure: no I/O.
 */
public final class RecordMapper {
    /** What to send. {@code fields} is null for a delete. */
    public record Write(String path, Map<String, Object> fields) {
        /** Returns {@code true} when this write represents a node deletion ({@code fields == null}). */
        public boolean delete() {
            return fields == null;
        }
    }

    private static final Pattern HOLE = Pattern.compile("\\{([^{}]+)}");

    private final String defaultTemplate;
    private final Map<String, String> topicTemplates;
    private final Map<String, String> fieldMap;
    private final List<String> exclude;
    private final boolean deleteOnNull;
    private final String deleteField;
    private final String deleteValue;

    /** Creates a record mapper from the validated sink connector configuration. */
    public RecordMapper(OliviaDbSinkConfig c) {
        this.defaultTemplate = (String) c.originals().get(OliviaDbSinkConfig.PATH);
        this.topicTemplates = c.topicPaths();
        this.fieldMap = c.fieldMap();
        this.exclude = c.getList(OliviaDbSinkConfig.FIELDS_EXCLUDE);
        this.deleteOnNull = c.getBoolean(OliviaDbSinkConfig.DELETE_ON_NULL);
        this.deleteField = c.getString(OliviaDbSinkConfig.DELETE_FIELD);
        this.deleteValue = c.getString(OliviaDbSinkConfig.DELETE_VALUE);
    }

    /** Converts one Kafka Connect {@link SinkRecord} into an OliviaDB upsert or delete {@link Write}; throws {@link DataException} if the template or record cannot be mapped. */
    public Write map(SinkRecord r) {
        String template = topicTemplates.getOrDefault(r.topic(), defaultTemplate);
        if (template == null) {
            throw new DataException("no path template for topic " + r.topic() + " (set oliviadb.path or oliviadb.topic."
                    + r.topic() + ".path)");
        }
        String path;
        try {
            path = "/v1/aggregates/" + resolve(template, r);
        } catch (DataException e) {
            if (r.value() == null && deleteOnNull) {
                throw new DataException(
                        "tombstone at " + where(r) + " cannot be applied: " + e.getMessage()
                                + "; a tombstone has no value, so its node can only be found by a path template"
                                + " that uses {key}, {key.a.b} and {topic} (OliviaDB/oliviadb#686)",
                        e);
            }
            throw e;
        }
        if (r.value() == null) {
            if (deleteOnNull) {
                return new Write(path, null);
            }
            throw new DataException(
                    "null value at " + where(r) + " and " + OliviaDbSinkConfig.DELETE_ON_NULL + " is false");
        }
        if (deleteField != null && deleteValue.equals(text(lookup(r, "value." + deleteField, false)))) {
            return new Write(path, null);
        }
        Map<String, Object> fields = new LinkedHashMap<>();
        if (fieldMap.isEmpty()) {
            Object v = plain(r.value(), r.valueSchema());
            if (!(v instanceof Map<?, ?> m)) {
                throw new DataException("the value at " + where(r) + " is not a struct or a map; set oliviadb.fields");
            }
            for (var e : m.entrySet()) {
                String k = String.valueOf(e.getKey());
                if (!exclude.contains(k)) {
                    fields.put(k, e.getValue());
                }
            }
        } else {
            for (var e : fieldMap.entrySet()) {
                fields.put(e.getKey(), lookup(r, e.getValue(), true));
            }
        }
        return new Write(path, fields);
    }

    private static String where(SinkRecord r) {
        return r.topic() + "-" + r.kafkaPartition() + "@" + r.kafkaOffset();
    }

    private String resolve(String template, SinkRecord r) {
        Matcher m = HOLE.matcher(template);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String ref = m.group(1);
            String s;
            if ("topic".equals(ref)) {
                s = r.topic();
            } else {
                Object v = lookup(r, ref, false);
                if (v == null || v instanceof Map || v instanceof List) {
                    throw new DataException("{" + ref + "} of the path template is "
                            + (v == null ? "missing or null" : "not a scalar") + " at " + where(r));
                }
                s = text(v);
            }
            if (s.isEmpty()) {
                throw new DataException("{" + ref + "} of the path template is empty at " + where(r));
            }
            m.appendReplacement(out, Matcher.quoteReplacement(KeyText.encodePart(s)));
        }
        m.appendTail(out);
        return out.toString();
    }

    /** {@code key}, {@code key.a.b}, {@code value}, {@code value.a.b}. */
    private static Object lookup(SinkRecord r, String ref, boolean mappedField) {
        String[] parts = ref.split("\\.");
        Object cur;
        switch (parts[0]) {
            case "key" -> cur = plain(r.key(), r.keySchema());
            case "value" -> cur = plain(r.value(), r.valueSchema());
            default -> throw new DataException("unknown reference " + ref + ": use key, key.a.b, value.a.b or topic");
        }
        for (int i = 1; i < parts.length; i++) {
            if (cur instanceof Map<?, ?> m) {
                cur = m.get(parts[i]);
            } else if (cur == null && !mappedField) {
                return null;
            } else {
                throw new DataException(ref + ": " + String.join(".", java.util.Arrays.copyOfRange(parts, 0, i))
                        + " is not a struct or a map at " + where(r));
            }
        }
        return cur;
    }

    private static String text(Object v) {
        return v == null ? null : v instanceof byte[] b ? Base64.getEncoder().encodeToString(b) : String.valueOf(v);
    }

    /**
     * A Connect value as plain JSON values (maps, lists, strings, numbers, booleans, null).
     * Logical types follow the Connect schema: Decimal as the plain decimal text (OliviaDB's
     * decimal fields take text), Timestamp as an RFC 3339 instant in UTC, Date as {@code
     * yyyy-mm-dd}, Time as {@code hh:mm:ss.SSS}, bytes as Base64.
     */
    static Object plain(Object v, Schema schema) {
        if (v == null) {
            return null;
        }
        if (v instanceof Struct s) {
            Map<String, Object> m = new LinkedHashMap<>();
            for (Field f : s.schema().fields()) {
                m.put(f.name(), plain(s.get(f), f.schema()));
            }
            return m;
        }
        if (v instanceof Map<?, ?> m) {
            Map<String, Object> out = new LinkedHashMap<>();
            Schema vs = schema == null ? null : schema.valueSchema();
            for (var e : m.entrySet()) {
                out.put(String.valueOf(e.getKey()), plain(e.getValue(), vs));
            }
            return out;
        }
        if (v instanceof List<?> l) {
            Schema vs = schema == null ? null : schema.valueSchema();
            return l.stream().map(x -> plain(x, vs)).toList();
        }
        if (v instanceof BigDecimal d) {
            return d.toPlainString();
        }
        if (v instanceof java.util.Date d) {
            String name = schema == null ? null : schema.name();
            if (org.apache.kafka.connect.data.Date.LOGICAL_NAME.equals(name)) {
                return LocalDate.ofEpochDay(Math.floorDiv(d.getTime(), 86_400_000L))
                        .toString();
            }
            if (org.apache.kafka.connect.data.Time.LOGICAL_NAME.equals(name)) {
                return LocalTime.ofNanoOfDay(Math.floorMod(d.getTime(), 86_400_000L) * 1_000_000L)
                        .toString();
            }
            return Instant.ofEpochMilli(d.getTime())
                    .atOffset(ZoneOffset.UTC)
                    .toInstant()
                    .toString();
        }
        if (v instanceof byte[] b) {
            return Base64.getEncoder().encodeToString(b);
        }
        if (v instanceof java.nio.ByteBuffer bb) {
            byte[] b = new byte[bb.remaining()];
            bb.duplicate().get(b);
            return Base64.getEncoder().encodeToString(b);
        }
        if (v instanceof Number || v instanceof Boolean || v instanceof String) {
            return v;
        }
        throw new DataException("unsupported value of type " + v.getClass().getName());
    }
}
