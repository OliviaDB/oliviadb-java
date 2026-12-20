// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.oliviadb.data.layout.EntityLayout;
import com.oliviadb.data.layout.RegistryLayoutHook;
import com.oliviadb.data.mapping.OliviaDbMappingContext;
import com.oliviadb.dli.ConnectOptions;
import com.oliviadb.dli.DliProgram;
import com.oliviadb.dli.DliStatus;
import com.oliviadb.dli.OliviaDbSystem;
import com.oliviadb.dli.Runtime;
import com.oliviadb.dli.mapping.Field;
import com.oliviadb.dli.mapping.Key;
import com.oliviadb.dli.mapping.Segment;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link RegistryLayoutHook} gives the class's layout as the call site's layout ({@code
 * DliProgram.callLayout}, C ABI 16; spec {@code dli-programs.md} 3.5) with the class's mapping as
 * its source text (spec {@code schema.md} 4.2), in process and through a DL/I server (client
 * mode, where registering a layout on the system is refused: spec {@code dli-programs.md} 2.1).
 * The database is tools/dli/bankdb.dbd, which the test server also serves.
 */
class RegistryLayoutHookTest {
    @Segment(name = "CUST", database = "BANKDB", length = 20)
    record HookCust(
            @Key @Field(name = "CUSTNO", offset = 0, length = 6)
            String number,

            @Field(name = "CNAME", offset = 6, length = 10) String name) {}

    final EntityLayout layout = (EntityLayout) new OliviaDbMappingContext()
            .getRequiredPersistentEntity(HookCust.class)
            .layout(Runtime.ASCII_BE);

    static String fixture(String name) throws Exception {
        return Files.readString(Path.of("../../tools/dli", name));
    }

    static String sha256(String s) throws Exception {
        return HexFormat.of()
                .formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
    }

    /** One ISRT of a root (key {@code key}) through the hook, as the template makes it. */
    void write(OliviaDbSystem sys, RegistryLayoutHook hook, String key) throws Exception {
        sys.define(fixture("bankdb.dbd")).define(fixture("readpsb.psb"));
        try (DliProgram p = sys.schedule("READPSB", Runtime.ASCII_BE)) {
            hook.beforeWrite(p, 1, "ISRT", layout, 0);
            assertTrue(hook.numberOf(p, layout) >= 1);
            byte[] seg = (key + "HOOK          XXXX").getBytes(StandardCharsets.ISO_8859_1);
            assertEquals(DliStatus.OK, p.pcb(1).call("ISRT", seg, "CUST     "));
        }
    }

    @Test
    void sourceTextIsTheMapping() {
        assertEquals(
                "@Segment(name = \"CUST\", database = \"BANKDB\", length = 20)\n"
                        + HookCust.class.getName() + "\n"
                        + "@Field(name = \"CUSTNO\", offset = 0, length = 6, type = CHAR) number\n"
                        + "@Field(name = \"CNAME\", offset = 6, length = 10, type = CHAR) name\n",
                layout.sourceText());
        assertTrue(
                layout.registrationJson().contains(",\"text\":\"@Segment(name = \\\"CUST\\\""),
                layout.registrationJson());
    }

    @Test
    void inProcess(@TempDir Path dir) throws Exception {
        try (OliviaDbSystem sys = OliviaDbSystem.open(dir)) {
            write(sys, new RegistryLayoutHook(), "H00001");
            Path f = dir.resolve("export.jsonl");
            assertEquals(1, sys.exportJson("BANKDB", -1, f));
            String line = Files.readString(f);
            assertTrue(line.contains("\"layout\":\"" + layout.id() + "\""), line);
        }
    }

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
            // The same test also runs in spring-data-oliviadb-boot3 (its sources are this module's) against
            // the same server, whose store keeps the root: a fixed key would answer II (segment exists,
            // IMS Application Programming APIs, ISRT status codes) the second time. A key of its own.
            String key = String.format("H%05d", Long.remainderUnsigned(System.nanoTime(), 100000));
            write(sys, new RegistryLayoutHook(), key);
        }
        HttpRequest r = HttpRequest.newBuilder(
                        URI.create(System.getenv("OLIVIADB_SERVER_URL") + "/v1/admin/layouts/" + layout.id()))
                .header("Authorization", "Token " + System.getenv("OLIVIADB_ADMIN_KEY"))
                .build();
        HttpResponse<String> resp = HttpClient.newHttpClient().send(r, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, resp.statusCode(), resp.body());
        String body = resp.body();
        assertTrue(body.contains("\"kind\":\"java\""), body);
        assertTrue(body.contains("\"name\":\"" + HookCust.class.getName() + "\""), body);
        assertTrue(body.contains("\"digest\":\"sha256:" + sha256(layout.sourceText()) + "\""), body);
    }
}
