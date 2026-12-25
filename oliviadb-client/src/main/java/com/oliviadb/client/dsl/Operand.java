// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

/**
 * A value of a comparison in a {@code where} or {@code after} that is read from a node in the same
 * transaction (spec {@code native-protocol.md} 4.11, capability {@code txn.condition-of}).
 */
public final class Operand {
    private final String field;
    private final String of;

    private Operand(String field, String of) {
        this.field = field;
        this.of = of;
    }

    /**
     * The field {@code field} (its name in the schema) of the node at {@code node}.
     *
     * @param node a node's path
     * @param field the field
     * @return the operand
     */
    public static Operand fieldOf(NodePath<?> node, String field) {
        return new Operand(field, node.path().text());
    }

    com.fasterxml.jackson.databind.node.ObjectNode wire() {
        return Conn.object().put("field", field).put("of", of);
    }
}
