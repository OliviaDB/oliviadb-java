// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.modeltest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.oliviadb.client.JsonTransport;
import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.model.EntityDb;
import com.oliviadb.client.model.OtherCaseException;
import com.oliviadb.client.model.StaleEntityException;
import com.oliviadb.client.schema.SchemaEmitter;
import com.oliviadb.client.schema.SchemaException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Variants in the class model (spec sdk-model.md 1.5, OliviaDB/oliviadb#634): the cases of a {@code variant on} are
 * the application's subclasses. The expected values are the specification's.
 */
class ModelVariantsLiveTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String OLV = SchemaEmitter.emit("parties", 1, Party.class);

    @TempDir
    static Path dir;

    private static ModelServer server;

    @BeforeAll
    static void start() throws Exception {
        server = ModelServer.start(dir, OLV);
    }

    @AfterAll
    static void stop() {
        if (server != null) {
            server.close();
        }
    }

    /** The writes that are sent, in the shape of the conformance file. */
    private static final class Recording implements JsonTransport {
        final OliviaDbClient real;
        final List<ObjectNode> sent = new ArrayList<>();

        Recording(OliviaDbClient real) {
            this.real = real;
        }

        @Override
        public JsonNode request(String method, String path, Object body) {
            record(method, path, body);
            return real.request(method, path, body);
        }

        @Override
        public JsonNode requestKeyed(String method, String path, Object body, String key) {
            record(method, path, body);
            return real.requestKeyed(method, path, body, key);
        }

        private void record(String method, String path, Object body) {
            if (!"GET".equals(method)) {
                ObjectNode request =
                        JSON.createObjectNode().put("method", method).put("path", path);
                if (body != null) {
                    ObjectNode b = ((ObjectNode) body).deepCopy();
                    b.remove("idempotency_key");
                    request.set("body", b);
                }
                sent.add(request);
            }
        }
    }

    private final Recording wire = new Recording(server.client(ModelServer.KEY));
    private final EntityDb db = EntityDb.open(wire, "parties", 1, Party.class);
    private final String name = fresh();
    private final String p = fresh();
    private final String o = fresh();

    private static String fresh() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    private void two() {
        db.insert(new NaturalPerson(p, name, LocalDate.parse("1990-01-02"), "ann"));
        db.insert(new Organisation(o, name, "trust", o.substring(0, 12)));
    }

    private Party get(String id) {
        return db.repository(Party.class).get(db.ref(Party.class, id));
    }

    private JsonNode stored(String id) {
        return wire.real.request("GET", "/v1/aggregates/Party/" + id, null).get("fields");
    }

    @Test
    void theConformanceCase() throws Exception {
        JsonNode doc;
        try (var in = getClass().getResourceAsStream("/conformance/model-variants.json")) {
            doc = JSON.readTree(in);
        }
        assertEquals(1, doc.get("version").asInt());
        assertEquals(doc.get("schema").asText(), OLV);
        wire.sent.clear();
        db.insert(new NaturalPerson("p1", "Ada", LocalDate.parse("1990-01-02"), "ann"));
        Party loaded = get("p1");
        String version = loaded.version.toString();
        db.changeCase(loaded, new Organisation("p1", "Ada", "company", "R1"));
        List<JsonNode> expected = new ArrayList<>();
        doc.get("cases")
                .forEach(c -> c.get("requests").forEach(r -> {
                    r.path("body").path("ops").forEach(op -> {
                        if (op.path("since").asText().equals("$v")) {
                            ((ObjectNode) op).put("since", version);
                        }
                    });
                    expected.add(r);
                }));
        assertEquals(expected, wire.sent);
        assertEquals(doc.get("cases").get(1).get("stored"), stored("p1"));
    }

    @Test
    void eachNodeIsReadAsItsCase() {
        two();
        NaturalPerson person = assertInstanceOf(NaturalPerson.class, get(p));
        Organisation org = assertInstanceOf(Organisation.class, get(o));
        assertEquals(name + " (NaturalPerson)", person.label());
        assertEquals("trust", org.kind);
        List<String> listed = new ArrayList<>();
        db.repository(Party.class)
                .listBy(Party_.NAME, name)
                .forEach(x -> listed.add(x.getClass().getSimpleName()));
        assertEquals(
                List.of("NaturalPerson", "Organisation"),
                listed.stream().sorted().toList());
        List<String> people = db.repository(NaturalPerson.class).list().limit(100).stream()
                .map(x -> x.id)
                .toList();
        assertTrue(people.contains(p) && !people.contains(o), people.toString());
        assertEquals("ann", db.repository(NaturalPerson.class).get(db.ref(NaturalPerson.class, p)).nick);
        var refused = assertThrows(
                OtherCaseException.class,
                () -> db.repository(NaturalPerson.class).get(db.ref(NaturalPerson.class, o)));
        assertTrue(refused.getMessage().contains("NaturalPerson"), refused.getMessage());
        assertTrue(refused.getMessage().contains("trust"), refused.getMessage());
        db.runTxn(tx -> {
            assertInstanceOf(Organisation.class, tx.get(tx.ref(Party.class, o)));
            assertThrows(
                    OtherCaseException.class,
                    () -> db.repository(NaturalPerson.class).find(db.ref(NaturalPerson.class, o)));
        });
    }

    @Test
    void aSaveNeverChangesTheCase() {
        two();
        Organisation org = (Organisation) get(o);
        org.reg_no = "R-" + o.substring(0, 8);
        db.save(org);
        assertEquals("R-" + o.substring(0, 8), ((Organisation) get(o)).reg_no);
        org.kind = "company";
        var refused = assertThrows(IllegalArgumentException.class, () -> db.save(org));
        assertTrue(refused.getMessage().contains("changeCase"), refused.getMessage());
        var next = new NaturalPerson(o, name, LocalDate.parse("2000-05-06"), "bo");
        var receipt = db.changeCase(org, next);
        assertInstanceOf(NaturalPerson.class, receipt.value().orElseThrow());
        assertEquals(
                JSON.createObjectNode()
                        .put("name", name)
                        .put("kind", "person")
                        .put("born", "2000-05-06")
                        .put("nick", "bo"),
                stored(o));
        assertTrue(db.repository(Organisation.class)
                .findBy(Organisation_.REG_NO, "R-" + o.substring(0, 8))
                .isEmpty());
        assertThrows(StaleEntityException.class, () -> db.save(org));
        db.runTxn(tx -> {
            Party person = tx.get(tx.ref(Party.class, o));
            tx.changeCase(person, new Organisation(o, "renamed", "company", o.substring(0, 12)));
        });
        Organisation again = (Organisation) get(o);
        assertEquals(List.of("company", "renamed"), List.of(again.kind, again.name));
        assertEquals(
                o,
                db.repository(Organisation.class)
                        .findBy(Organisation_.REG_NO, o.substring(0, 12))
                        .orElseThrow()
                        .id);
    }

    @Test
    void aCaseTheClassesDoNotKnow(@TempDir Path other) throws Exception {
        String newer = OLV.replace("trust = \"T\" }", "trust = \"T\", fund = \"F\" }")
                .replace("    company, trust {", "    fund {\n      isin: string(12)\n    }\n    company, trust {");
        try (ModelServer next = ModelServer.start(other, newer)) {
            OliviaDbClient client = next.client(ModelServer.KEY);
            client.request(
                    "POST",
                    "/v1/aggregates/Party/f1",
                    JSON.readTree("{\"fields\":{\"name\":\"Fund\",\"kind\":\"fund\",\"isin\":\"X\"}}"));
            EntityDb old = EntityDb.open(client, "parties", 1, Party.class);
            Party fund = old.repository(Party.class).get(old.ref(Party.class, "f1"));
            OtherParty unknown = assertInstanceOf(OtherParty.class, fund);
            assertEquals("fund", unknown.kind);
            unknown.name = "Fund 2";
            old.save(unknown);
            assertEquals(
                    JSON.readTree("{\"name\":\"Fund 2\",\"kind\":\"fund\",\"isin\":\"X\"}"),
                    client.request("GET", "/v1/aggregates/Party/f1", null).get("fields"));
            OtherParty made = new OtherParty();
            made.kind = "fund";
            assertThrows(IllegalArgumentException.class, () -> old.insert(made));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> old.changeCase(unknown, new NaturalPerson("f1", "n", LocalDate.EPOCH, "x")));
        }
    }

    @Test
    void aHiddenDiscriminatorOrCaseFieldIsRefusedAtOpen(@TempDir Path other) throws Exception {
        for (String hidden : List.of("kind", "nick")) {
            String shown = List.of("name", "kind", "born", "nick", "reg_no").stream()
                    .filter(x -> !x.equals(hidden))
                    .collect(java.util.stream.Collectors.joining(", "));
            String narrow = OLV.substring(0, OLV.indexOf("\nindex "))
                    + "\nprofile app for service \"app\" {\n  consistency strong\n  txn scope aggregate\n"
                    + "  get Party/{id} fields(" + shown + ")\n}\n";
            Path at = Files.createDirectory(other.resolve(hidden));
            try (ModelServer next = ModelServer.start(at, narrow)) {
                var refused = assertThrows(
                        SchemaException.class,
                        () -> EntityDb.open(next.client(ModelServer.KEY), "parties", 1, Party.class));
                assertTrue(refused.getMessage().contains(hidden), refused.getMessage());
            }
        }
    }

    @Test
    void casesThatAreRecords(@TempDir Path other) throws Exception {
        String olv = SchemaEmitter.emit("assets", 1, Asset.class) + """

                profile app for service "app" {
                  consistency strong
                  txn scope aggregate
                  get Asset/{id}
                  insert Asset
                  update Asset/{id}
                }
                """;
        assertTrue(
                olv.contains("  key id: string(32)\n  owner: string(80)\n  form: enum { car = \"c\", flat = \"f\" }\n"),
                olv);
        try (ModelServer next = ModelServer.start(other, olv)) {
            EntityDb assets = EntityDb.open(next.client(ModelServer.KEY), "assets", 1, Asset.class);
            assets.insert(new Flat("a1", "Ada", 3));
            Asset read = assets.repository(Asset.class).get(assets.ref(Asset.class, "a1"));
            assertEquals(new Flat("a1", "Ada", 3), read);
            assets.update((Flat) read, new Flat("a1", "Bob", 3));
            Asset now = assets.repository(Asset.class).get(assets.ref(Asset.class, "a1"));
            assertEquals(new Flat("a1", "Bob", 3), now);
            assets.changeCase(now, new Car("a1", "Bob", "AB-1"));
            assertEquals(
                    new Car("a1", "Bob", "AB-1"), assets.repository(Asset.class).get(assets.ref(Asset.class, "a1")));
            assertEquals(
                    "Bob",
                    assets.repository(Car.class)
                            .get(assets.ref(Car.class, "a1"))
                            .owner());
            assets.runTxn(tx -> {
                tx.set(tx.ref(Asset.class, "a1"), Asset_.OWNER, "Cy");
            });
            assertEquals(
                    "Cy",
                    assets.repository(Car.class)
                            .get(assets.ref(Car.class, "a1"))
                            .owner());
        }
    }
}
