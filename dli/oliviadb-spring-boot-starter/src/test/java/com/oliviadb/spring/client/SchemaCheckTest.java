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

    /** The generated classes as codegen writes them: the plain one carries the schema, the native one did not. */
    public static class BankDb {
        public static final String SCHEMA = "bank";
        public static final int VERSION = 3;
        public static final java.util.Map<String, String> LAYOUTS = java.util.Map.of("Customer", "sha256:aa");
    }

    public static class BankNativeDb {}

    private static org.apache.commons.logging.Log log() {
        return org.mockito.Mockito.mock(org.apache.commons.logging.Log.class);
    }

    /** OliviaDB/oliviadb#271: warn is the default and must not stop an application whose server is not up yet. */
    @Test
    void warnDoesNotStopTheStartWhenTheServerIsDown() {
        com.oliviadb.client.OliviaDbClient http = org.mockito.Mockito.mock(com.oliviadb.client.OliviaDbClient.class);
        org.mockito.Mockito.when(http.catalog())
                .thenThrow(new IllegalStateException("503 unavailable: ConnectException"));
        org.apache.commons.logging.Log log = log();
        SchemaCheck.run(SchemaCheck.Mode.WARN, Generated.class, http, log);
        org.mockito.Mockito.verify(log).warn(org.mockito.ArgumentMatchers.contains("not done"));
    }

    @Test
    void failRefusesToStartWhenTheCheckCannotRun() {
        com.oliviadb.client.OliviaDbClient http = org.mockito.Mockito.mock(com.oliviadb.client.OliviaDbClient.class);
        org.mockito.Mockito.when(http.catalog())
                .thenThrow(new IllegalStateException("503 unavailable: ConnectException"));
        IllegalStateException down = assertThrows(
                IllegalStateException.class,
                () -> SchemaCheck.run(SchemaCheck.Mode.FAIL, Generated.class, http, log()));
        assertTrue(
                down.getMessage().contains("cannot run") && down.getMessage().contains("ConnectException"),
                down.getMessage());
        // No connection at all to ask.
        IllegalStateException none = assertThrows(
                IllegalStateException.class,
                () -> SchemaCheck.run(SchemaCheck.Mode.FAIL, Generated.class, null, null, log()));
        assertTrue(none.getMessage().contains("no connection"), none.getMessage());
        // A db-class that declares no schema (a plain Db): asked for, so not skipped silently.
        IllegalStateException plain = assertThrows(
                IllegalStateException.class,
                () -> SchemaCheck.run(SchemaCheck.Mode.FAIL, com.oliviadb.client.dsl.Db.class, null, null, log()));
        assertTrue(plain.getMessage().contains("declares no SCHEMA"), plain.getMessage());
        // warn says nothing about a class with nothing to compare.
        org.apache.commons.logging.Log quiet = log();
        SchemaCheck.run(SchemaCheck.Mode.WARN, com.oliviadb.client.dsl.Db.class, null, null, quiet);
        org.mockito.Mockito.verifyNoInteractions(quiet);
    }

    /** The generated native class (the one a service with a change stream must use) is checked too. */
    @Test
    void theNativeDbClassIsCheckedThroughItsPlainTwin() throws Exception {
        assertEquals("bank", SchemaCheck.declared(BankNativeDb.class)[0]);
        assertEquals(java.util.Map.of("Customer", "sha256:aa"), SchemaCheck.declaredLayouts(BankNativeDb.class));
        com.oliviadb.client.OliviaDbClient http = org.mockito.Mockito.mock(com.oliviadb.client.OliviaDbClient.class);
        org.mockito.Mockito.when(http.catalog())
                .thenReturn(JSON.readTree("{\"schema\":{\"name\":\"bank\",\"version\":4}}"));
        IllegalStateException e = assertThrows(
                IllegalStateException.class,
                () -> SchemaCheck.run(SchemaCheck.Mode.FAIL, BankNativeDb.class, http, log()));
        assertTrue(e.getMessage().contains("bank version 4"), e.getMessage());
    }

    /** With only a native connection the server's registry is asked for each layout of the code. */
    @Test
    void failWorksOverTheNativeProtocol() throws Exception {
        com.oliviadb.client.NativeTransport nat = org.mockito.Mockito.mock(com.oliviadb.client.NativeTransport.class);
        org.mockito.Mockito.when(nat.layoutGet("sha256:aa"))
                .thenThrow(com.oliviadb.client.OliviaDbException.of(
                        404, JSON.readTree("{\"type\":\"not-found\",\"detail\":\"no layout sha256:aa\"}")));
        IllegalStateException e = assertThrows(
                IllegalStateException.class,
                () -> SchemaCheck.run(SchemaCheck.Mode.FAIL, BankDb.class, null, nat, log()));
        assertTrue(e.getMessage().contains("Customer (sha256:aa)"), e.getMessage());
        org.apache.commons.logging.Log log = log();
        SchemaCheck.run(SchemaCheck.Mode.WARN, BankDb.class, null, nat, log);
        org.mockito.Mockito.verify(log).warn(org.mockito.ArgumentMatchers.contains("Customer (sha256:aa)"));
        // A layout the server knows: no difference.
        com.oliviadb.client.NativeTransport known = org.mockito.Mockito.mock(com.oliviadb.client.NativeTransport.class);
        SchemaCheck.run(SchemaCheck.Mode.FAIL, BankDb.class, null, known, log());
        org.mockito.Mockito.verify(known).layoutGet("sha256:aa");
    }

    /** Against the test server over the native protocol: its registry knows the Shelf layout and not another. */
    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named = "OLIVIADB_NATIVE_TLS", matches = "1")
    void theServersRegistryAnswersForTheLayoutsOfTheCode() {
        String[] a = System.getenv("OLIVIADB_NATIVE_ADDR").split(":");
        var tls = new com.oliviadb.client.NativeClient.TlsOptions()
                .caFile(java.nio.file.Path.of(System.getenv("OLIVIADB_CA_FILE")));
        try (var nat = com.oliviadb.client.NativeClient.connectTls(
                a[0], Integer.parseInt(a[1]), tls, "token", System.getenv("OLIVIADB_API_KEY"))) {
            String shelf = "sha256:f4ed0c00aa38967bf3950edf7f24f8a2c90bee02b76dafe62818192b4c09425c";
            assertNull(SchemaCheck.unknownLayouts(nat, java.util.Map.of("Shelf", shelf), "sdk", 1));
            String other = "sha256:" + "0".repeat(64);
            String diff = SchemaCheck.unknownLayouts(nat, java.util.Map.of("Shelf", shelf, "Gone", other), "sdk", 2);
            assertNotNull(diff);
            assertTrue(diff.contains("Gone (" + other + ")") && !diff.contains("Shelf ("), diff);
        }
    }
}
