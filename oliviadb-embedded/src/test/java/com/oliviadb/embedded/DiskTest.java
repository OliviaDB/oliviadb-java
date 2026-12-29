// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.embedded;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * The database on disk (core docs/embedded-database.md): what is acknowledged is there after a reopen and
 * after the process is killed, one holder at a time, refusals that say why.
 */
@Timeout(600)
class DiskTest {
    static final String SCHEMA = """
            schema ledger version 1
            aggregate Shelf {
              key id: string(8)
              1 count: int32
            }
            profile svc for service "svc" {
              txn scope cross
              get Shelf/{id}
              insert Shelf
            }
            """;

    @TempDir
    Path tmp;

    @BeforeAll
    static void library() {
        if ("1".equals(System.getenv("OLIVIADB_REQUIRE_EMBEDDED"))) {
            assertTrue(Embedded.available(), "OLIVIADB_REQUIRE_EMBEDDED=1 and the embedded library is not found");
        } else {
            assumeTrue(Embedded.available(), "the embedded library is not found (OLIVIADB_EMBEDDED_LIB)");
        }
    }

    static void insert(EmbeddedClient c, String id) {
        c.request("POST", "/v1/aggregates/Shelf/" + id, Map.of("fields", Map.of("count", 1)));
    }

    static boolean there(EmbeddedClient c, String id) {
        int status = c.exchange("GET", "/v1/aggregates/Shelf/" + id, null).status();
        assertTrue(status == 200 || status == 404, "status " + status);
        return status == 200;
    }

    static String refused(Path dir, Embedded.Mode mode) {
        return assertThrows(
                        EmbeddedException.class, () -> Embedded.openAt(dir, SCHEMA, mode, Embedded.Durability.SYNCED))
                .getMessage();
    }

    @Test
    void whatIsWrittenIsThereAfterReopening() {
        for (Embedded.Durability durability : Embedded.Durability.values()) {
            Path dir = tmp.resolve(durability.name());
            try (Embedded db = Embedded.openAt(dir, SCHEMA, Embedded.Mode.CREATE, durability)) {
                insert(db.client("t", "svc"), "A1");
            }
            try (Embedded db = Embedded.openAt(dir, SCHEMA)) {
                assertTrue(there(db.client("t", "svc"), "A1"));
            }
        }
    }

    @Test
    void refusalsSayWhyAndNothingAnswersAfterClose() {
        Path dir = tmp.resolve("db");
        assertTrue(refused(dir, Embedded.Mode.OPEN).contains("there is no database"));
        Embedded db = Embedded.openAt(dir, SCHEMA);
        assertTrue(refused(dir, Embedded.Mode.OPEN_OR_CREATE).contains("in use"));
        EmbeddedClient c = db.client("t", "svc");
        db.close();
        db.close();
        assertTrue(assertThrows(EmbeddedException.class, () -> there(c, "A1"))
                .getMessage()
                .contains("closed"));
        assertTrue(refused(dir, Embedded.Mode.CREATE).contains("there already"));
    }

    @Test
    void closeWaitsForTheCallsInProgress() throws InterruptedException {
        Path dir = tmp.resolve("db");
        Embedded db = Embedded.openAt(dir, SCHEMA);
        List<String> acked = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch some = new CountDownLatch(20);
        List<Thread> writers = new ArrayList<>();
        for (int w = 0; w < 4; w++) {
            String tag = "w" + w;
            writers.add(new Thread(() -> {
                EmbeddedClient c = db.client("t", "svc");
                try {
                    for (int i = 0; i < 10_000; i++) {
                        insert(c, tag + "-" + i);
                        acked.add(tag + "-" + i);
                        some.countDown();
                    }
                } catch (EmbeddedException e) {
                    assertTrue(e.getMessage().matches(".*(closed|unknown).*"), e.getMessage());
                }
            }));
        }
        writers.forEach(Thread::start);
        assertTrue(some.await(60, TimeUnit.SECONDS));
        db.close();
        for (Thread t : writers) {
            t.join(60_000);
            assertFalse(t.isAlive());
        }
        try (Embedded again = Embedded.openAt(dir, SCHEMA)) {
            EmbeddedClient c = again.client("t", "svc");
            for (String id : acked) {
                assertTrue(there(c, id), "lost " + id);
            }
        }
    }

    @Test
    void anAdministratorBacksUpAndTheBackupRestores() {
        Path dir = tmp.resolve("db");
        try (Embedded db = Embedded.openAt(dir, SCHEMA)) {
            insert(db.client("t", "svc"), "A1");
            db.admin().releaseHistory();
            db.admin().backup(tmp.resolve("backup"));
        }
        Embedded.restoreBackup(tmp.resolve("backup"), tmp.resolve("restored"));
        try (Embedded db = Embedded.openAt(tmp.resolve("restored"), SCHEMA)) {
            assertTrue(there(db.client("t", "svc"), "A1"));
        }
    }

    /** A process that writes transactions of two inserts and prints each acknowledged one. */
    static final class Writer {
        public static void main(String[] args) {
            Embedded db = Embedded.openAt(Path.of(args[0]), SCHEMA);
            EmbeddedClient c = db.client("t", "svc");
            for (int i = 0; ; i++) {
                List<Map<String, Object>> ops = new ArrayList<>();
                for (String half : List.of("a", "b")) {
                    ops.add(Map.of(
                            "op", "insert", "path", "Shelf/" + args[1] + i + half, "fields", Map.of("count", i)));
                }
                c.request("POST", "/v1/txn", Map.of("ops", ops));
                System.out.println(i);
                System.out.flush();
            }
        }
    }

    @Test
    void aKilledProcessLosesNoAcknowledgedTransaction() throws IOException, InterruptedException {
        Path dir = tmp.resolve("db");
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = System.getProperty("java.class.path");
        int total = 0;
        int[] wanted = {1, 3, 17, 40, 90};
        for (int round = 0; round < wanted.length; round++) {
            String tag = String.valueOf("abcde".charAt(round));
            ProcessBuilder pb = new ProcessBuilder(java, "-cp", classpath, Writer.class.getName(), dir.toString(), tag);
            pb.redirectError(new File(tmp.toFile(), "writer.err"));
            Process p = pb.start();
            int acked = 0;
            try (BufferedReader out =
                    new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                while (acked < wanted[round]) {
                    assertNotNull(out.readLine(), "the writer ended: " + Files.readString(tmp.resolve("writer.err")));
                    acked++;
                }
                assertTrue(refused(dir, Embedded.Mode.OPEN).contains("in use"));
                p.toHandle().destroyForcibly(); // SIGKILL; Process.destroyForcibly would close the stream
                while (out.readLine() != null) {
                    acked++;
                }
            } finally {
                p.destroyForcibly();
                assertTrue(p.waitFor(60, TimeUnit.SECONDS));
            }
            try (Embedded db = Embedded.openAt(dir, SCHEMA)) {
                EmbeddedClient c = db.client("t", "svc");
                for (int i = 0; i < acked; i++) {
                    assertTrue(there(c, tag + i + "a") && there(c, tag + i + "b"), "lost " + i);
                }
                assertEquals(there(c, tag + acked + "a"), there(c, tag + acked + "b"), "torn");
            }
            total += acked;
        }
        assertTrue(total >= 151, "" + total);
    }
}
