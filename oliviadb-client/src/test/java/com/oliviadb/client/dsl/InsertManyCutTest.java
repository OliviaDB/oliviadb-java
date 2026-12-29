// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/** How a keyed {@code insertMany} cuts its rows (spec sdk-dsl.md 3.9). */
class InsertManyCutTest {
    private static List<ObjectNode> ops(int size, String... paths) {
        return Arrays.stream(paths)
                .map(p -> {
                    ObjectNode op = JsonNodeFactory.instance.objectNode().put("path", p);
                    return op.put("v", "x".repeat(size));
                })
                .toList();
    }

    private static List<String> cut(List<ObjectNode> ops, int chunk) {
        return V2Db.cutKeyed(ops, chunk).stream().map(r -> r[0] + " " + r[1]).toList();
    }

    @Test
    void theRowsAreCutByRootRowsAndBytes() {
        assertEquals(List.of("0 2", "2 3", "3 4"), cut(ops(1, "C/1/A/1", "C/1/A/2", "C/1/A/3", "C/2/A/1"), 2));
        // A root the server names is a record of its own.
        assertEquals(List.of("0 1", "1 2"), cut(ops(1, "C/+", "C/+"), 10));
        assertEquals(
                3,
                cut(ops(V2Db.LOAD_BYTES / 2, "C/1/A/1", "C/1/A/2", "C/1/A/3"), 10)
                        .size());
        assertEquals(List.of("0 1"), cut(ops(2 * V2Db.LOAD_BYTES, "C/1/A/1"), 10));
    }
}
