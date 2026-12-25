// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

/**
 * OliviaDB/oliviadb#557: a model carrying a path it was not read with (built or copied by the
 * program) is not turned into a handle, so it cannot be written to the record of that path. {@code
 * node()} of the record below is what {@code oliviadb codegen --lang java} writes.
 */
class NodeOriginTest {
    record Dept(String code, String title, Path path) {
        Path node() {
            return path.requireReadAs(this, "Dept", "Org.key(..).dept(..)");
        }
    }

    static final ModelType<Dept> DEPT = ModelType.<Dept>of("Org/Dept", "sha256:d")
            .key("code", FieldType.string(8))
            .field(1, "title", FieldType.string(80))
            .build(r -> new Dept(r.str("code"), r.str("title"), r.path()));

    private static Dept read(String org) throws JsonProcessingException {
        JsonNode v = new ObjectMapper()
                .readTree(
                        "{\"path\":\"Org/" + org + "/Dept/D1\",\"version\":1,\"type\":\"Dept\",\"layout\":\"sha256:d\","
                                + "\"key\":{\"code\":\"D1\"},\"fields\":{\"title\":\"t\"}}");
        return DEPT.decode(v);
    }

    @Test
    void theModelThatWasReadHasItsPath() throws Exception {
        Dept a = read("A");
        assertEquals("Org/A/Dept/D1", a.node().text());
        assertEquals("Org/A/Dept/D1", a.node().text());
    }

    @Test
    void aModelTheProgramBuiltIsRefused() throws Exception {
        Dept a = read("A");
        Dept v = read("V");
        for (Dept built : new Dept[] {
            new Dept(a.code(), a.title(), v.path()), // the path of another record
            new Dept(a.code(), "changed", a.path()), // a copy of its own
            new Dept(a.code(), a.title(), Path.of("Org/A/Dept/D1")),
        }) {
            IllegalStateException e = assertThrows(IllegalStateException.class, built::node);
            assertTrue(e.getMessage().contains("Org.key(..).dept(..)"), e.getMessage());
        }
    }
}
