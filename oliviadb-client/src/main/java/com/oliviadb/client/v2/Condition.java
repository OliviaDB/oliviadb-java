// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.v2;

import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * One condition of {@code where} or {@code after} (spec native-protocol.md 4.11): the node's field values
 * (a value, or a comparison such as {@code {"ge": "0"}}), with a name a refusal reports as {@code condition_name}.
 *
 * @param name the condition's name, or null
 * @param cond the field values
 */
public record Condition(String name, ObjectNode cond) {
    /**
     * An unnamed condition.
     *
     * @param cond the field values
     * @return the condition
     */
    public static Condition of(ObjectNode cond) {
        return new Condition(null, cond);
    }

    /**
     * The condition of a generated {@code ...Cond} object.
     *
     * @param name the condition's name, or null
     * @param c the generated condition
     * @return the condition
     */
    public static Condition of(String name, Cond c) {
        ObjectNode o = c.toCond();
        if (o.isEmpty()) {
            throw new WireException("a condition has at least one field");
        }
        return new Condition(name, o);
    }

    /**
     * The condition as it is sent.
     *
     * @return the object of {@code where} or {@code after}
     */
    public ObjectNode wire() {
        var o = com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode();
        if (name != null) {
            o.put("name", name);
        }
        o.set("cond", cond);
        return o;
    }
}
