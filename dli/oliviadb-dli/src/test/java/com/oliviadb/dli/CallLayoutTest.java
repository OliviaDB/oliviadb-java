// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A call site's layout ({@link DliProgram#callLayout}, C ABI 16 {@code oliviadb_call_layout};
 * spec {@code dli-programs.md} 3.5, {@code schema.md} 4.1 to 4.3) in process and through a DL/I
 * server: the layout's number (the same layout, the same number), refusals of a PCB the PSB does
 * not have and of a segment the database does not have, the writes after it recording the
 * layout and a write without it recording none, and the registry keeping the source's text
 * under its SHA-256 (FIPS 180-4).
 */
class CallLayoutTest {
    /** Segment CUST of tools/dli/bankdb.dbd (20 bytes), in spec schema.md 4.1's canonical form. */
    static final String CANONICAL = "{\"fields\":["
            + "{\"encoding\":\"char(819)\",\"length\":6,\"name\":\"CUSTNO\",\"number\":1,\"offset\":0},"
            + "{\"encoding\":\"char(819)\",\"length\":14,\"name\":\"REST\",\"number\":2,\"offset\":6}],"
            + "\"length\":20,\"node_type\":\"CUST\",\"variants\":[]}";

    static final String TEXT = "       01 CUST-REC.\n          05 CUSTNO PIC X(6).\n          05 REST   PIC X(14).\n";

    /** The canonical form with its source (kind, name, text) added before "variants". */
    static final String LAYOUT = CANONICAL.replace(
            ",\"variants\"",
            ",\"source\":{\"kind\":\"copybook\",\"name\":\"CALLSITE\",\"text\":"
                    + "\"       01 CUST-REC.\\n          05 CUSTNO PIC X(6).\\n          05 REST   PIC X(14).\\n\"}"
                    + ",\"variants\"");

    static final String NOSEG = "{\"fields\":[],\"length\":4,\"node_type\":\"NOSUCH\",\"variants\":[]}";

    static String sha256(String s) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The calls, the same in both modes; roots L00001 and L00002 with the layout, L00003 without. */
    static void calls(OliviaDbSystem sys) {
        sys.define(BasicScenarioTest.DBD).define(BasicScenarioTest.PSBA);
        try (DliProgram p = sys.schedule("READPSB", Runtime.ASCII_BE)) {
            Pcb pcb = p.pcb(1);
            int n = p.callLayout(1, LAYOUT, -1);
            assertTrue(n >= 1, "a local number: " + n);
            IllegalStateException e = assertThrows(IllegalStateException.class, () -> p.callLayout(2, LAYOUT, -1));
            assertTrue(e.getMessage().contains("PCB"), e.getMessage());
            assertThrows(IllegalStateException.class, () -> p.callLayout(1, NOSEG, -1));
            assertEquals(DliStatus.OK, pcb.call("ISRT", BasicScenarioTest.b("L00001ONE           "), "CUST     "));
            assertEquals(n, p.callLayout(1, LAYOUT, -1), "the same layout, the same number");
            assertEquals(DliStatus.OK, pcb.call("ISRT", BasicScenarioTest.b("L00002TWO           "), "CUST     "));
            assertEquals(DliStatus.OK, pcb.call("ISRT", BasicScenarioTest.b("L00003THREE         "), "CUST     "));
        }
    }

    @Test
    void inProcess(@TempDir Path dir) throws Exception {
        String id = "sha256:" + sha256(CANONICAL);
        try (OliviaDbSystem sys = OliviaDbSystem.open(dir)) {
            calls(sys);
            Path f = dir.resolve("export.jsonl");
            assertEquals(3, sys.exportJson("BANKDB", -1, f));
            List<String> lines = Files.readAllLines(f);
            assertTrue(lines.get(0).contains("\"layout\":\"" + id + "\""), lines.get(0));
            assertTrue(lines.get(1).contains("\"layout\":\"" + id + "\""), lines.get(1));
            assertFalse(lines.get(2).contains(id), "a write without a call site's layout: " + lines.get(2));
        }
    }

    /**
     * Client mode: the server registers the layout and the admin API shows it with its text
     * (tools/test-server.sh: OLIVIADB_DLI_TEST_SERVER, OLIVIADB_SERVER_URL, OLIVIADB_ADMIN_KEY).
     */
    @Test
    void throughAServer() throws Exception {
        String addr = System.getenv("OLIVIADB_DLI_TEST_SERVER");
        if (addr == null || addr.isEmpty()) {
            if ("1".equals(System.getenv("OLIVIADB_REQUIRE_DLI"))) {
                throw new AssertionError("OLIVIADB_REQUIRE_DLI=1 but OLIVIADB_DLI_TEST_SERVER is not set");
            }
            org.junit.jupiter.api.Assumptions.abort("SKIPPED: OLIVIADB_DLI_TEST_SERVER is not set (a DL/I server)");
        }
        ConnectOptions o =
                new ConnectOptions().key(System.getenv("OLIVIADB_API_KEY")).serverName("localhost");
        if (System.getenv("OLIVIADB_CA_FILE") != null) {
            o.caFile(System.getenv("OLIVIADB_CA_FILE"));
        }
        try (OliviaDbSystem sys = OliviaDbSystem.connect(addr, o)) {
            calls(sys);
        }
        String body = adminLayout("sha256:" + sha256(CANONICAL));
        assertTrue(body.contains("\"name\":\"CALLSITE\""), body);
        assertTrue(body.contains("\"digest\":\"sha256:" + sha256(TEXT) + "\""), body);
        assertTrue(body.contains("\"text\":\"" + TEXT.replace("\n", "\\n") + "\""), body);
    }

    /** GET /v1/admin/layouts/{id} of the test server with its admin key (spec openapi). */
    static String adminLayout(String id) throws Exception {
        HttpRequest r = HttpRequest.newBuilder(
                        URI.create(System.getenv("OLIVIADB_SERVER_URL") + "/v1/admin/layouts/" + id))
                .header("Authorization", "Token " + System.getenv("OLIVIADB_ADMIN_KEY"))
                .build();
        HttpResponse<String> resp = HttpClient.newHttpClient().send(r, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, resp.statusCode(), resp.body());
        return resp.body();
    }
}
