// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.modeltest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.model.Address;
import com.oliviadb.client.model.EntityDb;
import com.oliviadb.client.model.Ref;
import com.oliviadb.client.schema.Aggregate;
import com.oliviadb.client.schema.Child;
import com.oliviadb.client.schema.Field;
import com.oliviadb.client.schema.Key;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code conformance/model-twins.json} of the specification: a child with a unique key, two children with one key and
 * a child without a key, each listed, read, saved, referred to and deleted.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public class ModelTwinsConformanceTest {
    @Aggregate
    public static class Shop {
        @Key(type = "string(36)")
        String id;

        @Field(number = 1)
        Optional<Ref<Item>> pick_item = Optional.empty();

        @Field(number = 2)
        Optional<Ref<Order>> pick_order = Optional.empty();

        @Field(number = 3)
        Optional<Ref<Note>> pick_note = Optional.empty();

        Shop() {}

        Shop(String id) {
            this.id = id;
        }
    }

    /** What the three children have in common to the cases. */
    interface Labelled {
        String label();

        void label(String label);
    }

    @Child(parent = Shop.class, unique = true)
    public static class Item implements Labelled {
        @Key(type = "string(8)")
        String number;

        @Field(number = 1, type = "string(8)")
        String label;

        Item() {}

        Item(String number, String label) {
            this.number = number;
            this.label = label;
        }

        @Override
        public String label() {
            return label;
        }

        @Override
        public void label(String to) {
            label = to;
        }
    }

    @Child(parent = Shop.class, duplicate = true)
    public static class Order implements Labelled {
        @Key(type = "string(8)")
        String number;

        @Field(number = 1, type = "string(8)")
        String label;

        Order() {}

        Order(String number, String label) {
            this.number = number;
            this.label = label;
        }

        @Override
        public String label() {
            return label;
        }

        @Override
        public void label(String to) {
            label = to;
        }
    }

    @Child(parent = Shop.class, ordered = true)
    public static class Note implements Labelled {
        @Field(number = 1, type = "string(8)")
        String label;

        Note() {}

        Note(String label) {
            this.label = label;
        }

        @Override
        public String label() {
            return label;
        }

        @Override
        public void label(String to) {
            label = to;
        }
    }

    static final Class<?>[] CLASSES = {Shop.class, Item.class, Order.class, Note.class};

    static JsonNode document(String file) {
        try (var in = Files.newInputStream(Path.of(file))) {
            return new ObjectMapper().readTree(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Labelled get(EntityDb db, Address<? extends Labelled> at) {
        return db.repository(type(at)).get(ModelTwinsConformanceTest.<Labelled>cast(at));
    }

    @SuppressWarnings("unchecked")
    private static Class<Labelled> type(Address<? extends Labelled> at) {
        String path = at.toString();
        return (Class<Labelled>)
                (Class<?>) (path.contains("/Item") ? Item.class : path.contains("/Order") ? Order.class : Note.class);
    }

    static void run(EntityDb db, JsonNode steps) {
        var shopObject = new Shop(UUID.randomUUID().toString());
        db.insert(shopObject);
        var shop = db.ref(Shop.class, shopObject.id);
        Map<String, Address<? extends Labelled>> kept = new HashMap<>();
        for (JsonNode step : steps) {
            String at = step.toString();
            String label = step.path("label").asText();
            var address = kept.get(step.path("at").asText());
            Class<? extends Labelled> named = switch (step.path("type").asText()) {
                case "Item" -> Item.class;
                case "Order" -> Order.class;
                case "Note" -> Note.class;
                default -> null;
            };
            switch (step.get("do").asText()) {
                case "insert" -> {
                    String number = step.path("number").asText();
                    Labelled child = named == Item.class
                            ? new Item(number, label)
                            : named == Order.class ? new Order(number, label) : new Note(label);
                    kept.put(
                            step.get("as").asText(), db.insertUnder(shop, child).address());
                }
                case "list" -> {
                    List<String> labels = new ArrayList<>();
                    step.get("labels").forEach(l -> labels.add(l.asText()));
                    assertEquals(
                            labels,
                            db.repository(named).list(shop).stream()
                                    .map(Labelled::label)
                                    .toList(),
                            at);
                }
                case "get" -> assertEquals(label, get(db, address).label(), at);
                case "save" -> {
                    Labelled loaded = get(db, address);
                    loaded.label(label);
                    db.save(loaded);
                }
                case "delete" -> db.delete(ModelTwinsConformanceTest.<Labelled>cast(address));
                case "ref" -> {
                    Shop holder = db.repository(Shop.class).get(shop);
                    if (type(address) == (Class<?>) Item.class) {
                        holder.pick_item = Optional.of(Ref.of(cast(address)));
                    } else if (type(address) == (Class<?>) Order.class) {
                        holder.pick_order = Optional.of(Ref.of(cast(address)));
                    } else {
                        holder.pick_note = Optional.of(Ref.of(cast(address)));
                    }
                    db.save(holder);
                }
                case "follow" -> {
                    Shop holder = db.repository(Shop.class).get(shop);
                    Labelled got = named == Item.class
                            ? db.repository(Item.class).get(holder.pick_item.orElseThrow())
                            : named == Order.class
                                    ? db.repository(Order.class).get(holder.pick_order.orElseThrow())
                                    : db.repository(Note.class).get(holder.pick_note.orElseThrow());
                    assertEquals(label, got.label(), at);
                }
                default -> fail(at);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> Address<T> cast(Address<?> address) {
        return (Address<T>) address;
    }

    static final JsonNode DOC = document("src/test/resources/conformance/model-twins.json");

    @TempDir
    static Path dir;

    ModelServer server;
    OliviaDbClient client;
    EntityDb db;

    /** Over the transport under test. */
    EntityDb open() throws Exception {
        return EntityDb.open(client, "twins", 1, CLASSES);
    }

    @BeforeAll
    void start() throws Exception {
        server = ModelServer.start(dir, DOC.get("schema").asText());
        client = server.client(ModelServer.KEY);
        db = open();
    }

    @AfterAll
    void stop() throws Exception {
        if (server != null) {
            client.close();
            server.close();
        }
    }

    @TestFactory
    List<DynamicTest> cases() {
        List<DynamicTest> out = new ArrayList<>();
        DOC.get("cases")
                .forEach(c -> out.add(DynamicTest.dynamicTest(c.get("name").asText(), () -> run(db, c.get("steps")))));
        return out;
    }
}
