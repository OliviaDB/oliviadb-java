// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.schema;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Code-first schemas: annotated records emit the .olv text, which {@code oliviadb schema check}
 * accepts, a server deploys, {@code oliviadb codegen} turns back into equivalent records, and whose
 * incompatible changes are refused. The expected text (src/test/resources/bank.olv) is the canonical
 * layout of {@code oliviadb schema fmt}, written out by hand. The CLI and the server come from
 * OLIVIADB_CLI and OLIVIADB_SERVER_BIN (tools/test-server.sh sets them); the tests that need them are
 * skipped without them, or fail with OLIVIADB_REQUIRE_CLI=1.
 */
class SchemaEmitterTest {
    enum AccountStatus {
        open,
        closed
    }

    @Aggregate
    @Index(name = "customer_by_email", fields = "email", unique = true)
    @Profile(
            name = "app",
            service = "bank-app",
            settings = {"consistency strong", "txn scope cross max 4 records"},
            grants = {
                "get Customer/{id}/**",
                "list Customer limit 100",
                "insert Customer",
                "lookup customer_by_email -> Customer"
            })
    record Customer(
            @Key(type = "string(12)") String id,

            @com.oliviadb.client.schema.Field(
                    number = 1,
                    type = "string(80)",
                    pii = true,
                    piiClass = "name",
                    label = "Full name")
            String name,

            @com.oliviadb.client.schema.Field(number = 2, type = "string(120)")
            String email,

            @com.oliviadb.client.schema.Field(number = 3) LocalDate joined) {}

    @Child(parent = Customer.class, unique = true)
    record Account(
            @Key(type = "string(20)") String number,

            @com.oliviadb.client.schema.Field(number = 1, type = "string(3)")
            String currency,

            @com.oliviadb.client.schema.Field(number = 2, type = "decimal(18,2)")
            BigDecimal balance,

            @com.oliviadb.client.schema.Field(number = 3, type = "enum { open = \"O\", closed = \"C\" }")
            AccountStatus status) {}

    @Child(parent = Account.class, duplicate = true)
    record Txn(
            @Key(desc = true) Instant posted,
            @Key int seq,

            @com.oliviadb.client.schema.Field(number = 1, type = "decimal(18,2)")
            BigDecimal amount) {}

    @Child(parent = Customer.class, ordered = true)
    record Note(
            @com.oliviadb.client.schema.Field(number = 1, type = "text")
            String text) {}

    static String bank(int version) {
        return SchemaEmitter.emit("bank", version, Customer.class, Account.class, Txn.class, Note.class);
    }

    static String fixture() throws IOException {
        try (var in = SchemaEmitterTest.class.getResourceAsStream("/bank.olv")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    static final String CLI = System.getenv("OLIVIADB_CLI");
    static final String SERVER = System.getenv("OLIVIADB_SERVER_BIN");
    static final boolean REQUIRE = "1".equals(System.getenv("OLIVIADB_REQUIRE_CLI"));

    Path dir;
    final List<Process> procs = new ArrayList<>();

    @BeforeEach
    void setUp() throws IOException {
        dir = Files.createTempDirectory("olv-java");
    }

    @AfterEach
    void tearDown() throws IOException, InterruptedException {
        for (Process p : procs) {
            p.destroy();
            p.waitFor();
        }
        try (Stream<Path> w = Files.walk(dir)) {
            w.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        }
    }

    static void needTools() {
        if (CLI == null || SERVER == null) {
            assertFalse(REQUIRE, "OLIVIADB_CLI and OLIVIADB_SERVER_BIN are required (OLIVIADB_REQUIRE_CLI=1)");
            assumeTrue(false, "OLIVIADB_CLI / OLIVIADB_SERVER_BIN not set");
        }
    }

    static String run(int expect, String... args) throws IOException, InterruptedException {
        List<String> cmd = new ArrayList<>(List.of(CLI));
        cmd.addAll(List.of(args));
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(expect, p.waitFor(), out);
        return out;
    }

    @Test
    void emitsTheReferenceText() throws IOException {
        assertEquals(fixture(), bank(1));
    }

    @Test
    void refusesWhatTheSchemaLanguageCannotInfer() {
        @Aggregate
        record Bad(
                @Key(type = "string(4)") String id,

                @com.oliviadb.client.schema.Field(number = 1)
                byte[] raw) {}

        SchemaException e = assertThrows(SchemaException.class, () -> SchemaEmitter.emit("bad", 1, Bad.class));
        assertTrue(e.getMessage().contains("Bad.raw: give its type"), e.getMessage());
    }

    // docs/schema-language.md "Optional fields": the keyword follows the type, before pii.
    @Test
    void aValueOfSeveralPartsIsNamedAsNotAFieldType() {
        record Money(java.math.BigDecimal amount, String currency) {}
        @Aggregate
        record Priced(
                @Key(type = "string(8)") String id,
                @Field(number = 1) Money price) {}

        SchemaException e = assertThrows(SchemaException.class, () -> SchemaEmitter.emit("p", 1, Priced.class));
        assertTrue(e.getMessage().contains("Priced.price: Money is not a field type"), e.getMessage());
    }

    @Test
    void optionalFieldsAreWrittenWithTheKeyword() {
        @Aggregate
        record P(
                @Key(type = "string(4)") String id,

                @com.oliviadb.client.schema.Field(number = 1, type = "string(20)", optional = true, pii = true)
                String nick,

                @com.oliviadb.client.schema.Field(number = 2)
                java.util.Optional<Long> age,

                @com.oliviadb.client.schema.Field(number = 3)
                java.util.OptionalInt n,

                @com.oliviadb.client.schema.Field(number = 4, type = "text")
                String name) {}

        String olv = SchemaEmitter.emit("p", 1, P.class);
        assertTrue(olv.contains("  1 nick: string(20) optional pii\n"), olv);
        assertTrue(olv.contains("  2 age: int64 optional\n"), olv);
        assertTrue(olv.contains("  3 n: int32 optional\n"), olv);
        assertTrue(olv.contains("  4 name: text\n"), olv);

        @Aggregate
        record K(@Key(type = "string(4)") java.util.Optional<String> id) {}

        SchemaException e = assertThrows(SchemaException.class, () -> SchemaEmitter.emit("k", 1, K.class));
        assertTrue(e.getMessage().contains("K.id: a key part cannot be optional"), e.getMessage());
    }

    // OliviaDB/oliviadb#290: a Java enum has no stored value but its constant, so without an
    // explicit `type` each constant is its own stored text (docs/code-first.md "In your language").
    @com.oliviadb.client.schema.Aggregate(removed = "memo")
    record Unnumbered(
            @Key(type = "string(4)") String id,

            @com.oliviadb.client.schema.Field(type = "string(8)", renamedFrom = "name")
            String full,

            @com.oliviadb.client.schema.Field int born) {}

    @Test
    void numbersMayBeLeftToTheLockFile() {
        // schema.md 4.22: `name: type`, `renamed from`, `removed`.
        assertEquals(
                "schema s version 1\n\naggregate Unnumbered {\n  key id: string(4)\n  removed memo\n"
                        + "  full: string(8) renamed from name\n  born: int32\n}\n",
                SchemaEmitter.emit("s", 1, Unnumbered.class));
    }

    @Test
    void anEnumWithoutATypeStoresItsConstantNames() {
        @Aggregate
        record E(
                @Key(type = "string(4)") String id,

                @com.oliviadb.client.schema.Field(number = 1)
                AccountStatus status) {}

        assertTrue(SchemaEmitter.emit("e", 1, E.class)
                .contains("  1 status: enum { open = \"open\", closed = \"closed\" }\n"));
    }

    @Test
    void refusesAChildWithoutItsParent() {
        SchemaException e = assertThrows(SchemaException.class, () -> SchemaEmitter.emit("bad", 1, Account.class));
        assertTrue(e.getMessage().contains("Account: its parent Customer is not among the classes"), e.getMessage());
    }

    @Test
    void checkAndFmtAcceptTheEmittedText() throws Exception {
        needTools();
        Path f = dir.resolve("bank.olv");
        Files.writeString(f, bank(1));
        assertTrue(run(0, "schema", "check", f.toString()).contains("1 aggregates, 1 indexes, 1 profiles"));
        assertEquals(bank(1), run(0, "schema", "fmt", f.toString()));
    }

    @Test
    void codegenGivesRecordsWithTheSameComponents() throws Exception {
        needTools();
        Path f = dir.resolve("bank.olv");
        Files.writeString(f, bank(1));
        Path out = dir.resolve("gen");
        run(0, "codegen", f.toString(), "--lang", "java", "--out", out.toString());
        for (Class<?> c : List.of(Customer.class, Account.class, Txn.class, Note.class)) {
            String src = Files.readString(out.resolve("com/oliviadb/gen/bank/" + c.getSimpleName() + ".java"));
            Matcher m = Pattern.compile("public record New\\(([^)]*)\\)").matcher(src);
            assertTrue(m.find(), src);
            List<String> generated = new ArrayList<>();
            for (String part : m.group(1).split(",\\s*")) {
                generated.add(part.trim());
            }
            List<String> mine = new ArrayList<>();
            for (var rc : c.getRecordComponents()) {
                mine.add(rc.getType().getSimpleName() + " " + rc.getName());
            }
            assertEquals(mine, generated, c.getSimpleName());
        }
    }

    @Test
    void planAcceptsACompatibleChangeAndRefusesAnIncompatibleOne() throws Exception {
        needTools();
        Path deployed = dir.resolve("deployed.olv");
        Files.writeString(deployed, bank(1));
        SchemaTools.Plan ok = SchemaTools.plan(bank(2), deployed, CLI);
        assertEquals(0, ok.code(), ok.text());
        assertTrue(ok.text().contains("plan accepted"), ok.text());
        SchemaTools.Plan bad =
                SchemaTools.plan(bank(2).replace("key id: string(12)", "key id: string(20)"), deployed, CLI);
        assertEquals(3, bad.code(), bad.text());
        assertTrue(bad.text().contains("REFUSED"), bad.text());
    }

    static class BaseEntity {
        @Key(type = "string(12)")
        String id;
    }

    @Aggregate
    static class SubEntity extends BaseEntity {
        @com.oliviadb.client.schema.Field(number = 1)
        int n;
    }

    @Test
    void includesInheritedFields() {
        String olv = SchemaEmitter.emit("sub", 1, SubEntity.class);
        assertEquals("schema sub version 1\n\naggregate SubEntity {\n  key id: string(12)\n  1 n: int32\n}\n", olv);
    }

    @Aggregate(name = "Customer", history = "7y", subject = "id")
    @Index(name = "customer_by_email", fields = "email", unique = true)
    @Profile(
            name = "app",
            service = "app",
            grants = {"get Customer/{id}/**", "list Customer limit 50"})
    record ConformanceCustomer(
            @Key(type = "string(12)") String id,

            @com.oliviadb.client.schema.Field(
                    number = 1,
                    type = "string(80)",
                    pii = true,
                    piiClass = "name",
                    label = "Full name")
            String name,

            @com.oliviadb.client.schema.Field(number = 2) boolean active,

            @com.oliviadb.client.schema.Field(number = 3, type = "string(120)", optional = true)
            String email,

            @com.oliviadb.client.schema.Field(number = 4, type = "enum { active = \"A\", closed = \"C\" }")
            String status,

            @com.oliviadb.client.schema.Field(number = 5) int Größe) {}

    @Child(parent = ConformanceCustomer.class, name = "Account", unique = true)
    @Index(name = "account_by_opened", fields = "opened desc", async = true)
    record ConformanceAccount(
            @Key(type = "string(20)") String number,

            @com.oliviadb.client.schema.Field(number = 1, type = "decimal(18,2)")
            BigDecimal balance,

            @com.oliviadb.client.schema.Field(number = 2) LocalDate opened,

            @com.oliviadb.client.schema.Field(number = 3) Instant updated) {}

    @Test
    void emitsConformanceFixtureAndUnifiedCliExitCodes() throws Exception {
        String expected;
        try (var in = SchemaEmitterTest.class.getResourceAsStream("/conformance.olv")) {
            expected = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        String got = SchemaEmitter.emit("conformance", 1, ConformanceCustomer.class, ConformanceAccount.class);
        assertEquals(expected, got);
        assertEquals(0, SchemaTools.run(new String[] {"--help"}));
        assertEquals(0, SchemaTools.run(new String[] {"-h"}));
        assertEquals(2, SchemaTools.run(new String[] {"--bogus"}));
        assertEquals(2, SchemaTools.run(new String[] {"only-one-arg"}));
        assertEquals(1, SchemaTools.run(new String[] {"s", "1", "com.oliviadb.NoSuchClass"}));
        if (CLI != null) {
            Path f = dir.resolve("conformance.olv");
            Files.writeString(f, got);
            run(0, "schema", "check", f.toString());
            assertEquals(got, run(0, "schema", "fmt", f.toString()));
        }
    }

    @Test
    void devDeployIsOffByDefault() {
        // The environment of a test run does not set it (see devDeployWritesCompatibleChangesAndRefusesTheRest).
        assumeTrue(System.getenv(SchemaTools.DEV_DEPLOY_ENV) == null);
        SchemaException.DeployRefused e = assertThrows(
                SchemaException.DeployRefused.class, () -> SchemaTools.deployDev(bank(1), dir.resolve("s.olv"), CLI));
        assertTrue(e.getMessage().contains("dev auto-deploy is off"), e.getMessage());
        assertFalse(Files.exists(dir.resolve("s.olv")));
    }

    @Test
    void devDeployWritesCompatibleChangesAndRefusesTheRest() throws Exception {
        needTools();
        Path target = dir.resolve("schema.olv");
        // deployDevOptedIn is deployDev after its opt-in check (the environment cannot be set from Java).
        assertTrue(SchemaTools.deployDevOptedIn(bank(1), target, CLI));
        assertFalse(SchemaTools.deployDevOptedIn(bank(1), target, CLI));
        assertTrue(SchemaTools.deployDevOptedIn(bank(2), target, CLI));
        String before = Files.readString(target);
        assertThrows(
                SchemaException.DeployRefused.class,
                () -> SchemaTools.deployDevOptedIn(
                        bank(3).replace("key id: string(12)", "key id: string(20)"), target, CLI));
        assertEquals(before, Files.readString(target));
    }

    Process start(String schema) throws Exception {
        Files.writeString(dir.resolve("schema.olv"), schema);
        Process h = new ProcessBuilder(SERVER, "--hash-key", "k").start();
        String hash = new String(h.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
        h.waitFor();
        int port;
        try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            port = s.getLocalPort();
        }
        Files.writeString(
                dir.resolve("c.json"),
                "{\"listen\":\"127.0.0.1:" + port + "\",\"dir\":\"" + dir + "/data\",\"schema\":\"" + dir
                        + "/schema.olv\",\"api_keys\":[{\"sha256\":\"" + hash
                        + "\",\"tenant\":\"acme\",\"principal\":\"bank-app\",\"profiles\":[\"read\",\"memory\",\"admin\"]}]}");
        Process p = new ProcessBuilder(SERVER, "--config", dir.resolve("c.json").toString())
                .directory(dir.toFile())
                .redirectErrorStream(true)
                .redirectOutput(dir.resolve("server-" + port + ".log").toFile())
                .start();
        procs.add(p);
        ports.put(p, port);
        return p;
    }

    final java.util.Map<Process, Integer> ports = new java.util.HashMap<>();

    boolean ready(Process p) throws Exception {
        HttpClient c = HttpClient.newHttpClient();
        for (int i = 0; i < 300 && p.isAlive(); i++) {
            try {
                HttpResponse<String> r = c.send(
                        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + ports.get(p) + "/readyz"))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
                if (r.statusCode() == 200) {
                    return true;
                }
            } catch (IOException e) {
                Thread.sleep(100);
            }
        }
        return false;
    }

    @Test
    void aServerDeploysTheEmittedSchemaAndRefusesAnIncompatibleOne() throws Exception {
        needTools();
        Process a = start(bank(1));
        assertTrue(ready(a), "the server did not start with the emitted schema");
        a.destroy();
        a.waitFor();
        // The same data directory with a key part widened: the server does not start.
        Process b = start(bank(2).replace("key id: string(12)", "key id: string(20)"));
        assertNotEquals(0, b.waitFor());
        String log = Files.readString(dir.resolve("server-" + ports.get(b) + ".log"));
        assertTrue(log.contains("cannot replace the deployed schema"), log);
        Process c = start(bank(2));
        assertTrue(ready(c), "the server did not start with the compatible schema");
    }

    @Test
    void refusesAnUnannotatedClass() {
        // OliviaDB/oliviadb#627: passing a class without @Aggregate/@Child must fail, not emit an empty schema.
        record Plain(String id) {}
        SchemaException e = assertThrows(SchemaException.class, () -> SchemaEmitter.emit("x", 1, Plain.class));
        assertTrue(e.getMessage().contains("Plain"), e.getMessage());
    }

    @Test
    void aMarkedSchemaTakesUnmarkedValuesAndProjectionsButNoUnmarkedNode() {
        record Money(String currency) {}
        @com.oliviadb.client.schema.Projection(Account.class)
        record Part(@Field(number = 1) String name) {}
        record Forgotten(@Key(type = "string(8)") String id) {}
        @Aggregate(name = "Account")
        record Owner(@Key(type = "string(8)") String id) {}
        String alone = SchemaEmitter.emit("x", 1, Owner.class);
        assertEquals(alone, SchemaEmitter.emit("x", 1, Owner.class, Money.class));
        assertEquals(alone, SchemaEmitter.emit("x", 1, Owner.class, Part.class));
        SchemaException e =
                assertThrows(SchemaException.class, () -> SchemaEmitter.emit("x", 1, Owner.class, Forgotten.class));
        assertTrue(e.getMessage().contains("Forgotten"), e.getMessage());
    }
}
