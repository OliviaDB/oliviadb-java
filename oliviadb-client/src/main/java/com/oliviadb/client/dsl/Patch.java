// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * What an update changes: fields set, numbers added (the network API's relative update). Generated
 * per node type and profile ({@code new Account.Patch().setStatus(..).addBalance(..)}).
 */
public abstract class Patch {
    private final Map<String, Object> set = new LinkedHashMap<>();
    private final Map<String, Object> add = new LinkedHashMap<>();

    /** Set a field (its name in the language). */
    protected void putSet(String name, Object v) {
        if (v == null) {
            // A null was left out of the body: the update changed nothing and said nothing
            // (OliviaDB/oliviadb#338). Clearing an optional field is putClear.
            throw new NullPointerException(
                    name + ": null is not a value; to clear an optional field use its clear method");
        }
        if (add.containsKey(name)) {
            throw new IllegalStateException(name + ": cannot both set and add a field in one patch");
        }
        set.put(name, v);
    }

    /** What a cleared field holds in the set map: {@code null} on the wire (spec/schema.md 3). */
    static final Object CLEAR = new Object();

    /** Clear an optional field: it has no value afterwards. */
    protected void putClear(String name) {
        putSet(name, CLEAR);
    }

    /** Add to a numeric field. */
    protected void putAdd(String name, Object v) {
        java.util.Objects.requireNonNull(v, name + ": null is not a value to add");
        if (set.containsKey(name)) {
            throw new IllegalStateException(name + ": cannot both set and add a field in one patch");
        }
        add.put(name, v);
    }

    /** The body of the update: {@code fields} and {@code add}. */
    ObjectNode body(ModelType<?> t) {
        ObjectNode b = JsonNodeFactory.instance.objectNode();
        ObjectNode f = ModelType.encode(t.decl(), set, JsonNodeFactory.instance.objectNode());
        ObjectNode a = ModelType.encode(t.decl(), add, JsonNodeFactory.instance.objectNode(), false);
        if (f.isEmpty() && a.isEmpty()) {
            // An update that changes nothing is not sent: it would still write a new version.
            throw new IllegalArgumentException(t.tpath() + ": the patch sets and adds no field");
        }
        if (!f.isEmpty() || a.isEmpty()) {
            b.set("fields", f);
        }
        if (!a.isEmpty()) {
            b.set("add", a);
        }
        return b;
    }
}
