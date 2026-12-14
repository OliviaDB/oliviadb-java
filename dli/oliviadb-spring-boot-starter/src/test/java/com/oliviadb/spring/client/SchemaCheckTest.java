// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

/**
 * The catalog's {@code schema} member is specified in oliviadb-spec {@code sdk-dsl.md} 1 ({@code
 * {name, version}}); a difference in either is what the startup check reports.
 */
class SchemaCheckTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private static String diff(String catalog, String schema, int version) throws Exception {
        return SchemaCheck.difference(JSON.readTree(catalog), schema, version);
    }

    /** A generated class as codegen writes the constants. */
    public static class Generated {
        public static final String SCHEMA = "shop";
        public static final int VERSION = 3;
    }

    @Test
    void agreeingNameAndVersionAreNotADifference() throws Exception {
        assertNull(diff("{\"schema\":{\"name\":\"shop\",\"version\":3},\"aggregates\":[]}", "shop", 3));
    }

    @Test
    void anotherVersionOrNameIsNamedWithBothSides() throws Exception {
        String v = diff("{\"schema\":{\"name\":\"shop\",\"version\":4}}", "shop", 3);
        assertNotNull(v);
        assertTrue(v.contains("shop version 3") && v.contains("shop version 4"), v);
        String n = diff("{\"schema\":{\"name\":\"other\",\"version\":3}}", "shop", 3);
        assertNotNull(n);
        assertTrue(n.contains("other"), n);
    }

    /** OliviaDB/oliviadb#135: the same name and version, another layout of one type. */
    @Test
    void aChangedLayoutUnderTheSameVersionIsFound() throws Exception {
        var catalog = JSON.readTree("""
                {"schema":{"name":"shop","version":3},"aggregates":[{"name":"Shelf","types":[
                  {"name":"Shelf","parent":null,"layout":"sha256:aa"},
                  {"name":"Book","parent":"Shelf","layout":"sha256:bb"}]}]}
                """);
        var same = java.util.Map.of("Shelf", "sha256:aa", "Shelf/Book", "sha256:bb");
        assertTrue(SchemaCheck.layoutDifferences(catalog, same).isEmpty());
        var changed = java.util.Map.of("Shelf", "sha256:aa", "Shelf/Book", "sha256:b0");
        var found = SchemaCheck.layoutDifferences(catalog, changed);
        assertEquals(1, found.size(), found.toString());
        assertTrue(found.get(0).startsWith("Shelf/Book (code sha256:b0, server sha256:bb)"), found.get(0));
        // A type the caller's profile does not show is not compared.
        assertTrue(SchemaCheck.layoutDifferences(catalog, java.util.Map.of("Other", "sha256:cc"))
                .isEmpty());
    }

    @Test
    void theGeneratedClassListsItsLayouts() {
        assertEquals(java.util.Map.of("Shelf", "sha256:aa"), SchemaCheck.declaredLayouts(WithLayouts.class));
        assertNull(SchemaCheck.declaredLayouts(Generated.class));
    }

    /** A generated class as codegen writes it now. */
    public static class WithLayouts {
        public static final java.util.Map<String, String> LAYOUTS =
                java.util.Map.ofEntries(java.util.Map.entry("Shelf", "sha256:aa"));
    }

    @Test
    void aServerThatDoesNotSayWhichSchemaItServesIsNotAnError() throws Exception {
        assertNull(diff("{\"collections\":[]}", "shop", 3));
    }

    @Test
    void modesAndTheDeclaredConstants() {
        assertEquals(SchemaCheck.Mode.WARN, SchemaCheck.Mode.of(null));
        assertEquals(SchemaCheck.Mode.FAIL, SchemaCheck.Mode.of(" FAIL "));
        assertThrows(IllegalArgumentException.class, () -> SchemaCheck.Mode.of("maybe"));
        Object[] d = SchemaCheck.declared(Generated.class);
        assertEquals("shop", d[0]);
        assertEquals(3, d[1]);
        assertNull(SchemaCheck.declared(com.oliviadb.client.dsl.Db.class));
    }

    @Test
    void failModeStopsStartupAndWarnModeLogs() throws Exception {
        com.oliviadb.client.OliviaDbClient http = org.mockito.Mockito.mock(com.oliviadb.client.OliviaDbClient.class);
        org.mockito.Mockito.when(http.catalog())
                .thenReturn(JSON.readTree("{\"schema\":{\"name\":\"shop\",\"version\":9}}"));
        org.apache.commons.logging.Log log = org.mockito.Mockito.mock(org.apache.commons.logging.Log.class);
        IllegalStateException e = assertThrows(
                IllegalStateException.class, () -> SchemaCheck.run(SchemaCheck.Mode.FAIL, Generated.class, http, log));
        assertTrue(e.getMessage().contains("version 9"), e.getMessage());
        SchemaCheck.run(SchemaCheck.Mode.WARN, Generated.class, http, log);
        org.mockito.Mockito.verify(log).warn(org.mockito.ArgumentMatchers.contains("version 9"));
        SchemaCheck.run(SchemaCheck.Mode.OFF, Generated.class, http, log);
        org.mockito.Mockito.verifyNoMoreInteractions(log);
    }
}
