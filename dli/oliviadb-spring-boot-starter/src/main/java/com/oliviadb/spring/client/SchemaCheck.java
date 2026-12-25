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
        Object[] own = declaredBy(db);
        if (own != null) {
            return own;
        }
        Class<?> twin = twin(db);
        return twin == null ? null : declaredBy(twin);
    }

    private static Object[] declaredBy(Class<?> db) {
        try {
            Object name = db.getField("SCHEMA").get(null);
            Object version = db.getField("VERSION").get(null);
            return name instanceof String && version instanceof Integer ? new Object[] {name, version} : null;
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }

    /**
     * The plain generated class of the same schema ({@code BankDb} for {@code BankNativeDb} or
     * {@code BankHttpDb}) in the same package, for code generated before those carried the schema
     * constants too (OliviaDB/oliviadb#271); null when the class is none of those or the twin is
     * not there.
     */
    private static Class<?> twin(Class<?> db) {
        String name = db.getName();
        for (String infix : new String[] {"NativeDb", "HttpDb"}) {
            if (name.endsWith(infix) && !name.endsWith("." + infix)) {
                try {
                    return Class.forName(
                            name.substring(0, name.length() - infix.length()) + "Db", false, db.getClassLoader());
                } catch (ClassNotFoundException | LinkageError e) {
                    return null;
                }
            }
        }
        return null;
    }

    /** The layout ids the generated class lists by node type path ({@code LAYOUTS}), or null. */
    @SuppressWarnings("unchecked")
    static java.util.Map<String, String> declaredLayouts(Class<?> db) {
        try {
            return db.getField("LAYOUTS").get(null) instanceof java.util.Map<?, ?> m
                    ? (java.util.Map<String, String>) m
                    : null;
        } catch (ReflectiveOperationException e) {
            Class<?> twin = twin(db);
            return twin == null ? null : declaredLayouts(twin);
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
     * The check at startup over HTTP ({@code url}): see the overload that also takes a native
     * connection.
     */
    static void run(
            Mode mode, Class<?> db, com.oliviadb.client.OliviaDbClient http, org.apache.commons.logging.Log log) {
        run(mode, db, http, null, log);
    }

    /**
     * The check at startup. With an HTTP client ({@code url}) it reads the catalog and compares the
     * schema name, version and layouts. With only a native connection it asks the server for each
     * layout the code was generated with (the registry's {@code GET /v1/layouts/{id}}): a layout
     * the server does not know means the code was generated from a schema that is not deployed
     * (the native protocol has no catalog, so a schema newer than the code, whose old layouts the
     * registry keeps, is not found there: configure {@code url} too to compare versions).
     *
     * <p>{@code warn} logs a difference, and logs (it does not stop the start) when the check cannot
     * run because the server cannot be reached. {@code fail} stops the start on a difference, and
     * also when the check cannot run for any reason: the server does not answer, there is no
     * connection to ask, or the {@code db-class} declares no schema ({@code SCHEMA}/{@code
     * VERSION}), so that a check that was asked for is never silently skipped (OliviaDB/oliviadb#271).
     * A plain {@code Db} class has nothing to compare and is not checked in {@code warn} mode.
     */
    static void run(
            Mode mode,
            Class<?> db,
            com.oliviadb.client.OliviaDbClient http,
            com.oliviadb.client.NativeTransport nat,
            org.apache.commons.logging.Log log) {
        if (mode == Mode.OFF) {
            return;
        }
        Object[] d = declared(db);
        if (d == null) {
            if (mode == Mode.FAIL) {
                throw new IllegalStateException("oliviadb.client.schema-check=fail: the check cannot run: "
                        + db.getName() + " declares no SCHEMA and VERSION (a class generated by `oliviadb codegen`"
                        + " does); set oliviadb.client.db-class to the generated Db class, or schema-check to off");
            }
            return;
        }
        java.util.Map<String, String> layouts = declaredLayouts(db);
        String diff;
        if (http != null) {
            JsonNode catalog;
            try {
                catalog = http.catalog();
            } catch (RuntimeException e) {
                unreachable(mode, log, "the server's catalog cannot be read", e);
                return;
            }
            diff = difference(catalog, (String) d[0], (Integer) d[1]);
            if (diff == null && layouts != null) {
                java.util.List<String> changed = layoutDifferences(catalog, layouts);
                if (!changed.isEmpty()) {
                    diff = "the server serves the version the code was generated from, but another layout of "
                            + String.join(", ", changed)
                            + ": the schema changed without a new version; regenerate the client or deploy the schema"
                            + " the code was generated from";
                }
            }
        } else if (nat != null && layouts != null) {
            try {
                diff = unknownLayouts(nat, layouts, (String) d[0], (Integer) d[1]);
            } catch (RuntimeException e) {
                unreachable(mode, log, "the server's layouts cannot be read", e);
                return;
            }
        } else {
            if (mode == Mode.FAIL) {
                throw new IllegalStateException(
                        "oliviadb.client.schema-check=fail: the check cannot run: "
                                + (nat == null
                                        ? "there is no connection to ask (set oliviadb.client.url or native-address)"
                                        : db.getName()
                                                + " lists no layouts (LAYOUTS); regenerate the client with `oliviadb codegen`"));
            }
            return;
        }
        if (diff == null) {
            return;
        }
        if (mode == Mode.FAIL) {
            throw new IllegalStateException("oliviadb.client.schema-check=fail: " + diff);
        }
        log.warn("oliviadb.client.schema-check: " + diff);
    }

    private static void unreachable(Mode mode, org.apache.commons.logging.Log log, String what, RuntimeException e) {
        String why = what + " (" + e.getMessage() + ")";
        // A 403 is not a server that is away: the key may not read (OliviaDB/oliviadb#1155).
        boolean noRead = e instanceof com.oliviadb.client.OliviaDbException.ForbiddenException;
        if (noRead) {
            why += ": the key of oliviadb.client has no read scope";
        }
        if (mode == Mode.FAIL) {
            throw new IllegalStateException(
                    "oliviadb.client.schema-check=fail: the check cannot run: " + why
                            + (noRead ? "; give the key the read scope," : "; start the server first,")
                            + " or set schema-check to warn or off",
                    e);
        }
        log.warn("oliviadb.client.schema-check: not done, " + why
                + (noRead ? "; give the key the read scope, or set schema-check to off" : ""));
    }

    /**
     * Over the native protocol: the node types whose layout the code was generated with is not in the
     * server's registry; null when all are.
     */
    static String unknownLayouts(
            com.oliviadb.client.NativeTransport nat,
            java.util.Map<String, String> layouts,
            String schema,
            int version) {
        java.util.List<String> unknown = new java.util.ArrayList<>();
        new java.util.TreeMap<>(layouts).forEach((type, id) -> {
            try {
                nat.layoutGet(id);
            } catch (com.oliviadb.client.OliviaDbException.NotFoundException e) {
                unknown.add(type + " (" + id + ")");
            }
        });
        if (unknown.isEmpty()) {
            return null;
        }
        return "the code was generated from schema " + schema + " version " + version
                + ", but the server does not know the layout of " + String.join(", ", unknown)
                + ": regenerate the client with `oliviadb codegen` from the server's schema, or deploy the schema"
                + " the code was generated from";
    }
}
