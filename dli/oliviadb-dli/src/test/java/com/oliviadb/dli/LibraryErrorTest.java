// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * OliviaDB/oliviadb#1053: a damaged store and a missing scope are errors of their own type. The texts are the
 * library's: {@code corruption: <dir>: CURRENT is missing} and {@code ... needs the write scope (oliviadb.write) (403)}
 * of a DL/I server, which since 0.6.13 wants {@code read} for every PSB and {@code write} for one with PROCOPT A, I, R,
 * D or L. The server test needs {@code OLIVIADB_SERVER_BIN}.
 */
class LibraryErrorTest {
    @TempDir
    Path dir;

    @Test
    void aStoreWithoutCurrentIsDamaged() throws IOException {
        Path store = dir.resolve("store");
        try (OliviaDbSystem sys = OliviaDbSystem.open(store)) {
            sys.define(BasicScenarioTest.DBD).define(BasicScenarioTest.PSBL);
            sys.schedule("LOADPSB", Runtime.ASCII_BE).close();
        }
        Files.delete(store.resolve("CURRENT"));
        var damaged = assertThrows(StoreDamagedException.class, () -> OliviaDbSystem.open(store));
        assertEquals(OptionalInt.empty(), damaged.status());
        assertTrue(damaged.getMessage().contains("CURRENT"), damaged.getMessage());
        assertEquals(Optional.of(store.toRealPath()), damaged.path().map(p -> real(Path.of(p))));
    }

    @Test
    void anotherErrorOfTheLibraryIsNeither() {
        try (OliviaDbSystem sys = OliviaDbSystem.open(dir.resolve("store"))) {
            var error = assertThrows(LibraryException.class, () -> sys.define("NOT A DEFINITION"));
            assertEquals(LibraryException.class, error.getClass());
            assertEquals(OptionalInt.empty(), error.status());
        }
    }

    private static Path real(Path p) {
        try {
            return p.toRealPath();
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private static int freePort() throws IOException {
        try (var s = new ServerSocket(0)) {
            return s.getLocalPort();
        }
    }

    private static String key(String key, String scope) throws NoSuchAlgorithmException {
        String hash = HexFormat.of()
                .formatHex(MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8)));
        return "{\"sha256\": \"" + hash + "\", \"tenant\": \"t\", \"principal\": \"app\", \"scopes\": [\"" + scope
                + "\"]}";
    }

    @Test
    void aKeyWithoutTheScopeIsForbiddenWithIt() throws Exception {
        String binary = System.getenv("OLIVIADB_SERVER_BIN");
        Assumptions.assumeTrue(binary != null, "OLIVIADB_SERVER_BIN is not set (a DL/I server)");
        var openssl = new ProcessBuilder(("openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:P-256 -nodes -days 2"
                                + " -subj /CN=localhost -addext subjectAltName=DNS:localhost,IP:127.0.0.1"
                                + " -addext basicConstraints=critical,CA:FALSE -keyout key.pem -out cert.pem")
                        .split(" "))
                .directory(dir.toFile())
                .redirectErrorStream(true)
                .redirectOutput(dir.resolve("openssl.log").toFile())
                .start();
        assertTrue(openssl.waitFor(60, TimeUnit.SECONDS) && openssl.exitValue() == 0, "openssl");
        Files.createDirectory(dir.resolve("dli"));
        Files.writeString(dir.resolve("dli/bankdb.dbd"), BasicScenarioTest.DBD);
        Files.writeString(dir.resolve("dli/loadpsb.psb"), BasicScenarioTest.PSBL);
        Files.writeString(dir.resolve("dli/readpsb.psb"), BasicScenarioTest.PSBA);
        int http = freePort();
        int nat = freePort();
        Files.writeString(
                dir.resolve("config.json"), """
                {"listen": "127.0.0.1:%d", "native_listen": "127.0.0.1:%d", "dir": "data",
                 "tls": {"cert": "cert.pem", "key": "key.pem"},
                 "dli": {"store": "dli-store", "library": "dli", "programs": {"grants": {"app": ["READPSB"]}}},
                 "api_keys": [%s, %s]}
                """.formatted(http, nat, key("k-read", "read"), key("k-write", "write")));
        Process server = new ProcessBuilder(binary, "--config", "config.json")
                .directory(dir.toFile())
                .redirectErrorStream(true)
                .redirectOutput(dir.resolve("server.log").toFile())
                .start();
        try {
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            while (true) {
                try (var s = new Socket()) {
                    s.connect(new InetSocketAddress("127.0.0.1", nat), 1000);
                    break;
                } catch (IOException notYet) {
                    assertTrue(
                            server.isAlive() && System.nanoTime() < end, Files.readString(dir.resolve("server.log")));
                    server.waitFor(100, TimeUnit.MILLISECONDS);
                }
            }
            String address = "127.0.0.1:" + nat;
            var options = new ConnectOptions()
                    .caFile(dir.resolve("cert.pem").toString())
                    .serverName("localhost");
            var atConnect = assertThrows(
                    ForbiddenException.class, () -> OliviaDbSystem.connect(address, options.key("k-write")));
            assertEquals(OptionalInt.of(403), atConnect.status());
            assertEquals(Optional.of("oliviadb.read"), atConnect.scope());
            try (OliviaDbSystem sys = OliviaDbSystem.connect(address, options.key("k-read"))) {
                sys.define(BasicScenarioTest.DBD).define(BasicScenarioTest.PSBA);
                var atSchedule =
                        assertThrows(ForbiddenException.class, () -> sys.schedule("READPSB", Runtime.ASCII_BE));
                assertEquals(OptionalInt.of(403), atSchedule.status());
                assertEquals(Optional.of("oliviadb.write"), atSchedule.scope());
            }
        } finally {
            server.destroy();
            server.waitFor(30, TimeUnit.SECONDS);
        }
    }
}
