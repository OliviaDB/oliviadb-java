// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.modeltest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.model.AlreadyCommittedException;
import com.oliviadb.client.model.EntityDb;
import com.oliviadb.client.model.Ref;
import com.oliviadb.client.model.Tx;
import com.oliviadb.client.model.TxnOptions;
import com.oliviadb.client.schema.Aggregate;
import com.oliviadb.client.schema.Field;
import com.oliviadb.client.schema.Key;
import com.oliviadb.client.schema.SchemaEmitter;
import com.oliviadb.client.v2.KeyText;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Random;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A key may be any text: written, replayed under its idempotency key, read, listed and referred to.
 * The expected value is the key itself.
 */
class ModelKeysLiveTest {
    @Aggregate
    public record Member(
            @Key(type = "string(40)") String id,
            @Field(number = 1, type = "string(20)") String name) {}

    @Aggregate
    public record Note(
            @Key(type = "string(8)") String id,
            @Field(number = 1) Ref<Member> who) {}

    private static final Class<?>[] CLASSES = {Member.class, Note.class};

    private static List<String> keys() {
        var keys = new LinkedHashSet<>(
                List.of("a:b", ":", "urn:isbn:1", "%3A", "100%", "a/b", "a b", " ", "é~", "a,b", "**", "+"));
        int[] alphabet =
                "aZ0:%/ ,~*+=?#&@$!'();[]-._\"\\|^`{}<>é€𝄞".codePoints().toArray();
        var random = new Random(1975);
        for (int i = 0; i < 40; i++) {
            var key = new StringBuilder();
            for (int n = 1 + random.nextInt(10); n > 0; n--) {
                key.appendCodePoint(alphabet[random.nextInt(alphabet.length)]);
            }
            keys.add(key.toString());
        }
        return List.copyOf(keys);
    }

    @Test
    void everyCharacterIsWrittenAsTheServerWritesIt() {
        var chars = new ArrayList<String>(List.of("é", "€", "𝄞"));
        for (char c = 32; c < 127; c++) {
            chars.add(String.valueOf(c));
        }
        for (String c : chars) {
            var escaped = new StringBuilder();
            for (byte b : c.getBytes(StandardCharsets.UTF_8)) {
                escaped.append(String.format("%%%02X", b & 0xff));
            }
            String want = c.matches("[A-Za-z0-9\\-._:]") ? c : escaped.toString();
            assertEquals(want, KeyText.encodePart(c));
            assertEquals(c, KeyText.decodePart(want));
        }
        // What clients before 0.7.1 wrote for a colon.
        assertEquals("a:b", KeyText.decodePart("a%3Ab"));
    }

    @Test
    void aKeyOfAnyCharactersIsWrittenReplayedReadListedAndReferredTo(@TempDir Path dir) throws Exception {
        String schema = SchemaEmitter.emit("keys", 1, CLASSES) + """

                profile app for service "app" {
                  idempotency keep 1d
                  get    Member/{id}
                  list   Member limit 1000
                  insert Member
                  get    Note/{id}
                  insert Note
                }
                """;
        try (var server = ModelServer.start(dir, schema);
                var client = OliviaDbClient.builder(URI.create(server.url))
                        .apiKey(ModelServer.KEY)
                        .build()) {
            var db = EntityDb.open(client, "keys", 1, CLASSES);
            var members = db.repository(Member.class);
            List<String> keys = keys();
            for (int i = 0; i < keys.size(); i++) {
                String key = keys.get(i);
                var options = TxnOptions.key("k" + i);
                Consumer<Tx> work = tx -> tx.insert(new Member(key, "n"));
                db.runTxn(options, work);
                var address = db.ref(Member.class, key);
                var again = assertThrows(AlreadyCommittedException.class, () -> db.runTxn(options, work), key);
                assertEquals(
                        List.of(address),
                        again.result().receipts().stream()
                                .map(r -> (Object) r.address())
                                .toList(),
                        key);
                assertEquals(key, members.get(address).id());
                db.insert(new Note("n" + i, Ref.of(address)));
                Ref<Member> who = db.repository(Note.class)
                        .get(db.ref(Note.class, "n" + i))
                        .who();
                assertEquals(Ref.of(address), who, key);
                assertEquals(KeyText.encodePart(key), who.keys(), key);
                assertEquals(key, members.get(who).id());
            }
            var listed = members.list().stream().map(Member::id).sorted().toList();
            assertEquals(keys.stream().sorted().toList(), listed);
        }
    }
}
