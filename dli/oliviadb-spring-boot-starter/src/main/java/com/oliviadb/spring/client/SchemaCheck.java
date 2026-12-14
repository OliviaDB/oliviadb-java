// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Compares the schema name and version a generated {@code Db} class was built from ({@code SCHEMA},
 * {@code VERSION}) with the schema the server serves (the {@code schema} member of {@code GET
 * /v1/data/catalog}, spec {@code sdk-dsl.md} 1). A version is raised with every change of a type's
 * layout, so agreeing name and version mean the code and the server read the same layouts.
 */
final class SchemaCheck {
    private SchemaCheck() {}

    /** What {@code oliviadb.client.schema-check} does with a difference. */
    enum Mode {
        OFF,
        WARN,
        FAIL;

        static Mode of(String text) {
            if (text == null || text.isBlank()) {
                return WARN;
            }
            return switch (text.trim().toLowerCase(java.util.Locale.ROOT)) {
                case "off" -> OFF;
                case "warn" -> WARN;
                case "fail" -> FAIL;
                default ->
                    throw new IllegalArgumentException(
                            "oliviadb.client.schema-check: " + text + " is not off, warn or fail");
            };
        }
    }

    /** The generated class's schema name and version, or null when it declares none (plain Db). */
    static Object[] declared(Class<?> db) {
        try {
            Object name = db.getField("SCHEMA").get(null);
            Object version = db.getField("VERSION").get(null);
            return name instanceof String && version instanceof Integer ? new Object[] {name, version} : null;
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }

    /** The layout ids the generated class lists by node type path ({@code LAYOUTS}), or null. */
    @SuppressWarnings("unchecked")
    static java.util.Map<String, String> declaredLayouts(Class<?> db) {
        try {
            return db.getField("LAYOUTS").get(null) instanceof java.util.Map<?, ?> m
                    ? (java.util.Map<String, String>) m
                    : null;
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }

    /**
     * The node types whose layout in the catalog is not the one the code was generated for. The
     * catalog lists, per aggregate the caller may read, each type's current layout id; a type the
     * caller's profile does not show is not compared. A name and version that agree do not mean the
     * layouts do (a version is raised by whoever changes the schema, and that can be forgotten).
     */
    static java.util.List<String> layoutDifferences(JsonNode catalog, java.util.Map<String, String> declared) {
        java.util.Map<String, String> served = new java.util.TreeMap<>();
        for (JsonNode agg : catalog.path("aggregates")) {
            java.util.Map<String, JsonNode> byName = new java.util.HashMap<>();
            for (JsonNode t : agg.path("types")) {
                byName.put(t.path("name").asText(), t);
            }
            for (JsonNode t : agg.path("types")) {
                StringBuilder path = new StringBuilder(t.path("name").asText());
                for (JsonNode p = t; p.path("parent").isTextual(); ) {
                    p = byName.getOrDefault(
                            p.path("parent").asText(), com.fasterxml.jackson.databind.node.MissingNode.getInstance());
                    if (p.isMissingNode()) {
                        break;
                    }
                    path.insert(0, p.path("name").asText() + "/");
                }
                if (t.path("layout").isTextual()) {
                    served.put(path.toString(), t.path("layout").asText());
                }
            }
        }
        java.util.List<String> out = new java.util.ArrayList<>();
        new java.util.TreeMap<>(declared).forEach((type, id) -> {
            String now = served.get(type);
            if (now != null && !now.equals(id)) {
                out.add(type + " (code " + id + ", server " + now + ")");
            }
        });
        return out;
    }

    /**
     * The difference between the generated code and the catalog, or null when they agree or the
     * server does not say which schema it serves (an older server).
     */
    static String difference(JsonNode catalog, String schema, int version) {
        JsonNode served = catalog.path("schema");
        if (!served.isObject()
                || !served.path("name").isTextual()
                || !served.path("version").canConvertToLong()) {
            return null;
        }
        String name = served.path("name").asText();
        long v = served.path("version").asLong();
        if (name.equals(schema) && v == version) {
            return null;
        }
        return "the code was generated from schema " + schema + " version " + version + ", the server serves schema "
                + name + " version " + v + ": regenerate the client with `oliviadb codegen` from the server's schema,"
                + " or deploy the schema the code was generated from";
    }

    /**
     * The check at startup: reads the catalog over HTTP and warns or fails on a difference. Without
     * an HTTP client ({@code url}) or a generated class there is nothing to compare.
     */
    static void run(
            Mode mode, Class<?> db, com.oliviadb.client.OliviaDbClient http, org.apache.commons.logging.Log log) {
        if (mode == Mode.OFF || http == null) {
            return;
        }
        Object[] d = declared(db);
        if (d == null) {
            return;
        }
        JsonNode catalog = http.catalog();
        String diff = difference(catalog, (String) d[0], (Integer) d[1]);
        java.util.Map<String, String> layouts = declaredLayouts(db);
        if (diff == null && layouts != null) {
            java.util.List<String> changed = layoutDifferences(catalog, layouts);
            if (!changed.isEmpty()) {
                diff = "the server serves the version the code was generated from, but another layout of "
                        + String.join(", ", changed)
                        + ": the schema changed without a new version; regenerate the client or deploy the schema"
                        + " the code was generated from";
            }
        }
        if (diff == null) {
            return;
        }
        if (mode == Mode.FAIL) {
            throw new IllegalStateException("oliviadb.client.schema-check=fail: " + diff);
        }
        log.warn("oliviadb.client.schema-check: " + diff);
    }
}
