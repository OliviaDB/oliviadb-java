// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.*;

import com.oliviadb.client.LiveServerTest.NewShelf;
import com.oliviadb.client.LiveServerTest.Shelf;
import com.oliviadb.client.LiveServerTest.Shelves;
import com.oliviadb.client.dsl.CanWatch;
import com.oliviadb.client.dsl.Db;
import com.oliviadb.client.dsl.ModelType;
import com.oliviadb.client.dsl.NativeDb;
import com.oliviadb.client.dsl.Page;
import com.oliviadb.client.dsl.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * The examples of oliviadb-client/README.md for the 0.6 capabilities this client has ("Listing and
 * watching": descending and from; "Where the refusal came from": opIndex and reason; "Change streams:
 * where the stream starts"; "Busy servers"), run on a live server of their own (tools/spawn-server.py,
 * as LiveServerTest). Expected values follow from the writes made here and from core
 * docs/network-api.md. Not here, because this client has none yet: a transaction's idempotency key,
 * as-of by time, write conditions, group_by (SDK v2 items of 0.7.0).
 */
@EnabledIfEnvironmentVariable(named = "OLIVIADB_SERVER_BIN", matches = ".+")
public class ReadmeExamplesLiveTest {
    /** The watch grant of the sdk profile (Shelf/*) as a path the typed stream takes. */
    private static final class WatchShelves implements CanWatch<Shelf> {
        @Override
        public Path path() {
            return Path.of("Shelf/*");
        }

        @Override
        public Map<String, ModelType<? extends Shelf>> watchTypes() {
            return Map.of("Shelf", LiveServerTest.SHELF);
        }
    }

    private static List<String> ids(Page<Shelf> p) {
        return p.nodes().stream().map(Shelf::id).toList();
    }

    @Test
    void descendingFromOpIndexReasonStartOfStreamAndBusyRetry() throws Exception {
        try (LiveServerTest.Spawned s = new LiveServerTest.Spawned(null)) {
            Db db = new Db(s.http(Duration.ofSeconds(5)));
            String t = "j" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
            Shelves coll = new Shelves(Path.root("Shelf"));
            for (String k : List.of("a", "b", "c")) {
                db.insert(coll, new NewShelf(t + "-" + k, "L", 1));
            }
            // Newest first, and from a key (included): the listing's keys are this run's only.
            Page<Shelf> desc = db.list(coll)
                    .from(t + "-")
                    .to(t + "-z")
                    .limit(100)
                    .descending()
                    .send();
            assertEquals(List.of(t + "-c", t + "-b", t + "-a"), ids(desc));
            Page<Shelf> fromB =
                    db.list(coll).from(t + "-b").to(t + "-z").limit(100).send();
            assertEquals(List.of(t + "-b", t + "-c"), ids(fromB));

            // Where the refusal came from: the second operation of the transaction inserts a node that is there.
            var e = assertThrows(
                    OliviaDbException.ConflictException.class,
                    () -> db.txn(tx -> {
                        tx.insert(coll, new NewShelf(t + "-x", "L", 1));
                        tx.insert(coll, new NewShelf(t + "-a", "dup", 0));
                    }));
            assertEquals(1, e.opIndex().getAsInt());
            assertEquals("exists", e.reason().orElseThrow());
            assertTrue(
                    ids(db.list(coll).from(t + "-x").to(t + "-x").limit(10).send())
                            .isEmpty(),
                    "a refused transaction writes nothing");

            // The start of a change stream over the native protocol: a write made after the call is on it.
            try (NativeClient n = s.nativeClient().busyRetry(Duration.ZERO);
                    var stream = new NativeDb(n).watch(new WatchShelves()).stream()) {
                assertTrue(stream.startConfirmed());
                assertTrue(stream.startPosition().isPresent());
                db.insert(coll, new NewShelf(t + "-w", "W", 1));
                var change = stream.next();
                assertEquals("Shelf/" + t + "-w", change.path());
                assertEquals("insert", change.op());
            }
            // And over HTTP: the `started` event is waited for.
            try (ChangeEvents ev = s.http(Duration.ofSeconds(5)).changeStream(List.of("Shelf/*"), "now")) {
                assertTrue(ev.startConfirmed());
                assertTrue(ev.startPosition().isPresent());
            }
        }
    }
}
