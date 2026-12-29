// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The table of the spec's {@code transport-errors.md} ({@code conformance/transport-errors.json}),
 * every row over every transport against {@link FaultServer} (OliviaDB/oliviadb#1009, #1014, #1015).
 */
class TransportErrorsTest {
    private static final Duration RETRY_FOR = Duration.ofMillis(1200);
    private static final Duration TIMEOUT = Duration.ofMillis(500);
    private static final List<String> TLS_HTTP = List.of(
            "closed-in-setup", "setup-timeout", "untrusted-cert", "wrong-name", "missing-ca-file", "tls-to-plain");
    private static final List<String> TLS_NATIVE =
            List.of("untrusted-cert", "wrong-name", "missing-ca-file", "tls-to-plain");
    private static final List<String> AT_REQUEST = List.of(
            "reset-after-send", "timeout-after-send", "refused-credential", "503-retry-after", "503-bare", "503-final");
    private static final String MISSING = "/nonexistent/oliviadb-ca.pem";

    @TempDir
    static Path dir;

    private static Cert server;
    private static Cert other;
    private static Cert name;

    private record Cert(Path pem, SSLContext context) {}

    @BeforeAll
    static void certificates() throws Exception {
        server = certificate("server", "dns:localhost,ip:127.0.0.1");
        other = certificate("other", "dns:localhost,ip:127.0.0.1");
        name = certificate("name", "dns:other.example");
    }

    private static Cert certificate(String alias, String san) throws Exception {
        Path ks = dir.resolve(alias + ".p12");
        Path pem = dir.resolve(alias + ".pem");
        String keytool =
                Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
        run(
                keytool,
                "-genkeypair",
                "-alias",
                "s",
                "-keyalg",
                "EC",
                "-groupname",
                "secp256r1",
                "-dname",
                "CN=" + alias,
                "-ext",
                "san=" + san,
                "-validity",
                "2",
                "-keystore",
                ks.toString(),
                "-storepass",
                "changeit",
                "-storetype",
                "PKCS12");
        run(
                keytool,
                "-exportcert",
                "-rfc",
                "-alias",
                "s",
                "-keystore",
                ks.toString(),
                "-storepass",
                "changeit",
                "-file",
                pem.toString());
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (var in = Files.newInputStream(ks)) {
            store.load(in, "changeit".toCharArray());
        }
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(store, "changeit".toCharArray());
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(kmf.getKeyManagers(), null, null);
        return new Cert(pem, ctx);
    }

    private static void run(String... cmd) throws Exception {
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, p.waitFor(), out);
    }

    private static final class Setup implements AutoCloseable {
        String host = "127.0.0.1";
        int port;
        boolean tls;
        Path ca;
        final List<Integer> ports = new ArrayList<>();
        FaultServer bad;
        FaultServer good;

        @Override
        public void close() throws Exception {
            if (bad != null) {
                bad.close();
            }
            if (good != null) {
                good.close();
            }
        }
    }

    private static int closedPort() throws Exception {
        try (var s = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return s.getLocalPort();
        }
    }

    private static Setup setup(String fault, String transport, boolean pair) throws Exception {
        boolean nativeProtocol = transport.startsWith("native");
        var s = new Setup();
        s.tls = (nativeProtocol ? TLS_NATIVE : TLS_HTTP).contains(fault);
        Cert presented = "wrong-name".equals(fault) ? name : server;
        if (s.tls) {
            s.host = "localhost";
            s.ca = "missing-ca-file".equals(fault)
                    ? Path.of(MISSING)
                    : "untrusted-cert".equals(fault) ? other.pem() : presented.pem();
        }
        SSLContext context = s.tls || "plain-to-tls".equals(fault) ? presented.context() : null;
        switch (fault) {
            case "unknown-host" -> {
                s.host = "nonexistent.invalid";
                s.port = 1;
            }
            case "refused" -> s.port = closedPort();
            default -> {
                s.bad = new FaultServer(fault, nativeProtocol, context, 0);
                s.port = s.bad.port;
            }
        }
        s.ports.add(s.port);
        if (pair) {
            s.good = new FaultServer("ok", nativeProtocol, s.tls ? context : null, 0);
            s.ports.add(s.good.port);
        }
        return s;
    }

    private static OliviaDbClient http(Setup s) {
        var nodes = s.ports.stream()
                .map(p -> URI.create((s.tls ? "https://" : "http://") + s.host + ":" + p))
                .toList();
        var b = OliviaDbClient.builder(nodes)
                .apiKey("k")
                .retryFor(RETRY_FOR)
                .retries(1)
                .timeout(TIMEOUT);
        if (s.ca != null) {
            b.caFile(s.ca);
        }
        return b.build();
    }

    private static NativePool pool(Setup s) {
        var nodes = s.ports.stream().map(p -> s.host + ":" + p).toList();
        var pool = s.tls
                ? NativePool.tls(nodes, new NativeClient.TlsOptions().caFile(s.ca), "token", "k", 1, TIMEOUT)
                : NativePool.tcp(nodes, "token", "k", 1, TIMEOUT);
        return pool.retry(RETRY_FOR, 1).timeout(TIMEOUT);
    }

    private static <T> T await(CompletableFuture<T> f) throws Exception {
        try {
            return f.get(10, TimeUnit.SECONDS);
        } catch (java.util.concurrent.ExecutionException e) {
            if (e.getCause() instanceof Exception x) {
                throw x;
            }
            throw e;
        }
    }

    /** One request of the kind; what it failed with. */
    private static Throwable call(Setup s, String transport, String request) throws Exception {
        var json = new ObjectMapper();
        JsonNode keyed = json.readTree("{\"ops\":[],\"idempotency_key\":\"k1\"}");
        JsonNode plain = json.readTree("{\"ops\":[]}");
        Map<String, Object> body = Map.of("fields", Map.of("a", 1));
        Callable<Object> c = () -> {
            switch (transport) {
                case "http", "stream" -> {
                    try (var client = http(s)) {
                        if ("stream".equals(transport)) {
                            client.changeStream(List.of("Note/*"), "now").close();
                        } else if ("read".equals(request)) {
                            client.request("GET", "/v1/aggregates/Note/n1", null);
                        } else if ("keyed-write".equals(request)) {
                            client.requestKeyed("POST", "/v1/aggregates/Note/n1", body, "k1");
                        } else {
                            client.request("POST", "/v1/aggregates/Note/n1", body);
                        }
                    }
                }
                case "native" -> {
                    try (var pool = pool(s)) {
                        if ("read".equals(request)) {
                            pool.get("Note/n1", Map.of());
                        } else {
                            pool.txn("keyed-write".equals(request) ? keyed : plain);
                        }
                    }
                }
                default -> {
                    try (var pool = pool(s)) {
                        if ("read".equals(request)) {
                            await(pool.getAsync("Note/n1", Map.of()));
                        } else {
                            await(pool.txnAsync("keyed-write".equals(request) ? keyed : plain));
                        }
                    }
                }
            }
            return null;
        };
        try {
            c.call();
            return null;
        } catch (Exception e) {
            return e;
        }
    }

    private static void check(boolean ok, String what, Object said) {
        if (!ok) {
            throw new AssertionError(what + ": " + said);
        }
    }

    private static void cell(JsonNode row, String transport, String request, boolean pair) throws Exception {
        String fault = row.path("id").asText();
        JsonNode want = row.has("by_request") ? row.path("by_request").path(request) : row;
        boolean retried = want.path("retried").asBoolean();
        try (var s = setup(fault, transport, pair)) {
            long t = System.nanoTime();
            Throwable e = call(s, transport, request);
            Duration elapsed = Duration.ofNanos(System.nanoTime() - t);
            String said = e == null ? "" : e.getClass().getSimpleName() + " " + e.getMessage();
            String after = " (" + elapsed.toMillis() + " ms) " + said;
            check(elapsed.compareTo(Duration.ofSeconds(8)) < 0, "too long", after);
            if (pair) {
                if (retried) {
                    check(s.good.requests.get() > 0, "the second address was not asked", after);
                } else if (AT_REQUEST.contains(fault) && !"refused-credential".equals(fault)
                        || "plain-write".equals(request)) {
                    check(s.good.requests.get() == 0, "the second address was asked", after);
                } else {
                    check(elapsed.compareTo(RETRY_FOR.plus(TIMEOUT)) < 0, "not at once", after);
                }
                if (!retried && TLS_NATIVE.contains(fault)) {
                    // Spec 2.1: each address once at most, no second round, and the failure stays final.
                    check(s.bad == null || s.bad.connections.get() <= 1, "a second round", after);
                    check(s.good.connections.get() <= 1, "a second round", after);
                    if ("untrusted-cert".equals(fault) || "wrong-name".equals(fault)) {
                        check(e instanceof OliviaDbException x && !x.retryable(), "retryable", after);
                        check(String.valueOf(e).contains("certificate"), "not the certificate's error", after);
                    }
                }
                return;
            }
            check(e != null, "no error", after);
            if (s.bad != null) {
                int tried = (AT_REQUEST.contains(fault) ? s.bad.requests : s.bad.connections).get();
                check(retried ? tried > 1 : tried <= 1, retried ? "not retried" : "retried " + tried, after);
            } else if (retried) {
                check(elapsed.toMillis() > RETRY_FOR.toMillis() * 6 / 10, "not retried", after);
            }
            if (!retried) {
                check(elapsed.compareTo(RETRY_FOR.plus(TIMEOUT)) < 0, "not at once", after);
            }
            String kind = want.path("error").asText();
            var o = e instanceof OliviaDbException x ? x : null;
            boolean ok = switch (kind) {
                case "unavailable" -> e instanceof OliviaDbException.UnavailableException;
                case "outcome-unknown" -> e instanceof OliviaDbException.OutcomeUnknownException;
                case "authentication" -> e instanceof OliviaDbException.AuthenticationException;
                case "configuration" -> e instanceof java.io.UncheckedIOException;
                default -> false;
            };
            check(ok, "not " + kind, after);
            if (!"configuration".equals(kind)) {
                check(o.retryable() == want.path("retryable").asBoolean(), "retryable " + o.retryable(), after);
            }
            String text = said.toLowerCase(java.util.Locale.ROOT);
            for (JsonNode p : row.path("text")) {
                String wanted = p.asText()
                        .replace("{host}", s.host)
                        .replace("{port}", Integer.toString(s.port))
                        .replace("{path}", MISSING)
                        .replace("{detail}", FaultServer.DETAIL)
                        .replace("{ca_option}", "caFile");
                check(
                        text.contains(wanted.toLowerCase(java.util.Locale.ROOT)),
                        "`" + wanted + "` not in the text",
                        after);
                if ("{host}:{port}".equals(p.asText())) {
                    check(
                            e.getMessage().split(java.util.regex.Pattern.quote(wanted), -1).length == 2,
                            "the address is there once",
                            after);
                }
            }
            check(!e.getMessage().stripTrailing().endsWith(":"), "the text ends in a colon", after);
        }
    }

    /** An address that refuses for a moment (a restart, a failover behind one address). */
    private static void comeBack(String transport) throws Exception {
        int port = closedPort();
        var started = new CompletableFuture<FaultServer>();
        var t = new Thread(() -> {
            try {
                Thread.sleep(400);
                started.complete(new FaultServer("ok", transport.startsWith("native"), null, port));
            } catch (Exception e) {
                started.completeExceptionally(e);
            }
        });
        t.start();
        var s = new Setup();
        s.port = port;
        s.ports.add(port);
        Throwable e = call(s, transport, "read");
        try (var good = started.get(5, TimeUnit.SECONDS)) {
            check(good.requests.get() > 0, "not ridden out", e);
        }
    }

    private static void streamEnd(boolean retryable) throws Exception {
        try (var s = new FaultServer(retryable ? "stream-error-retryable" : "stream-error-final", false, null, 0);
                var c = OliviaDbClient.builder(URI.create("http://127.0.0.1:" + s.port))
                        .apiKey("k")
                        .retryFor(RETRY_FOR)
                        .build();
                var events = c.changeStream(List.of("Note/*"), "now")) {
            var e = assertThrows(OliviaDbException.class, events::hasNext);
            check(e.retryable() == retryable, "retryable " + e.retryable(), e.getMessage());
            if (!retryable) {
                check(!events.hasNext() && s.requests.get() == 1, "went on", s.requests.get());
            }
        }
    }

    private interface Cell {
        void run() throws Exception;
    }

    /** OliviaDB/oliviadb#659: a refusal of the second copy says nothing about the first. */
    @Test
    void aKeyedWriteWhoseResendIsRefusedStaysUnknown() throws Exception {
        for (String transport : List.of("http", "native", "native-async")) {
            try (var s = setup("lost-then-503-final", transport, false)) {
                Throwable e = call(s, transport, "keyed-write");
                check(e instanceof OliviaDbException.OutcomeUnknownException, transport, e);
                check(s.bad.requests.get() == 2, transport + " requests", s.bad.requests);
            }
        }
    }

    /**
     * OliviaDB/oliviadb#1230: once a copy of a write got 504 {@code outcome-unknown} (case a) or no
     * answer (case b), a call that gives up after later 503 refusals ends as {@link
     * OliviaDbException.OutcomeUnknownException} with the last refusal in its text (including {@code
     * remember}, keyed transactions, and async clients).
     */
    @Test
    void outcomeUnknownThen503StaysUnknownWithLastRefusal() throws Exception {
        String refused = "standby behind: durable writes blocked";
        var json = new ObjectMapper();
        JsonNode keyedTxn = json.readTree("{\"ops\":[],\"idempotency_key\":\"k1\"}");
        for (String fault : List.of("504-then-503", "lost-then-503")) {
            // HTTP remember (sync + async)
            try (var srv = new FaultServer(fault, false, null, 0);
                    var client = OliviaDbClient.builder(URI.create("http://127.0.0.1:" + srv.port))
                            .apiKey("k")
                            .retries(1)
                            .retryFor(Duration.ofMillis(100))
                            .timeout(TIMEOUT)
                            .build()) {
                Throwable syncErr = null;
                try {
                    client.remember("t", "x", "s1", List.of(), List.of());
                } catch (RuntimeException e) {
                    syncErr = e;
                }
                check(syncErr instanceof OliviaDbException.OutcomeUnknownException, "remember sync " + fault, syncErr);
                check(String.valueOf(syncErr).contains(refused), "remember sync text " + fault, syncErr);
                check(srv.requests.get() >= 2, "remember sync retried " + fault, srv.requests);
            }
            try (var srv = new FaultServer(fault, false, null, 0);
                    var client = OliviaDbClient.builder(URI.create("http://127.0.0.1:" + srv.port))
                            .apiKey("k")
                            .retries(1)
                            .retryFor(Duration.ofMillis(100))
                            .timeout(TIMEOUT)
                            .build()) {
                Throwable asyncErr = null;
                try {
                    await(client.requestAsync(
                            "POST", "/v1/memory/remember", Map.of("thread", "t", "text", "x", "step_id", "s1")));
                } catch (Exception e) {
                    asyncErr = e;
                }
                check(
                        asyncErr instanceof OliviaDbException.OutcomeUnknownException,
                        "remember async " + fault,
                        asyncErr);
                check(String.valueOf(asyncErr).contains(refused), "remember async text " + fault, asyncErr);
                check(srv.requests.get() >= 2, "remember async retried " + fault, srv.requests);
            }
            // HTTP keyed write + native sync & async keyed txn
            for (String transport : List.of("http", "native", "native-async")) {
                try (var srv = new FaultServer(fault, !"http".equals(transport), null, 0)) {
                    Throwable err = null;
                    if ("http".equals(transport)) {
                        try (var client = OliviaDbClient.builder(URI.create("http://127.0.0.1:" + srv.port))
                                .apiKey("k")
                                .retries(1)
                                .retryFor(Duration.ofMillis(100))
                                .timeout(TIMEOUT)
                                .build()) {
                            client.requestKeyed(
                                    "POST", "/v1/aggregates/Note/n1", Map.of("fields", Map.of("a", 1)), "k1");
                        } catch (RuntimeException e) {
                            err = e;
                        }
                    } else {
                        try (var pool = NativePool.tcp(List.of("127.0.0.1:" + srv.port), "token", "k", 1, TIMEOUT)
                                .retry(Duration.ofMillis(100), 1)
                                .timeout(TIMEOUT)) {
                            if ("native".equals(transport)) {
                                pool.txn(keyedTxn);
                            } else {
                                await(pool.txnAsync(keyedTxn));
                            }
                        } catch (Exception e) {
                            err = e;
                        }
                    }
                    check(err instanceof OliviaDbException.OutcomeUnknownException, transport + " " + fault, err);
                    check(String.valueOf(err).contains(refused), transport + " text " + fault, err);
                    check(srv.requests.get() >= 2, transport + " retried " + fault, srv.requests);
                }
            }
        }
    }

    @Test
    void theTable() throws Exception {
        JsonNode table;
        try (var in = getClass().getResourceAsStream("/conformance/transport-errors.json")) {
            table = new ObjectMapper().readTree(in);
        }
        var failed = new ArrayList<String>();
        var cells = new int[1];
        java.util.function.BiConsumer<String, Cell> record = (n, r) -> {
            cells[0]++;
            try {
                r.run();
            } catch (Exception | AssertionError e) {
                String m = String.valueOf(e.getMessage());
                failed.add(n + ": " + m.substring(0, Math.min(m.length(), 240)));
            }
        };
        for (JsonNode row : table.path("rows")) {
            String id = row.path("id").asText();
            for (JsonNode tr : row.path("transports")) {
                String transport = tr.asText();
                var requests = new ArrayList<String>();
                if (row.has("by_request") && !"stream".equals(transport)) {
                    row.path("by_request").fieldNames().forEachRemaining(requests::add);
                } else {
                    requests.add("read");
                }
                for (String request : requests) {
                    for (boolean pair : new boolean[] {false, true}) {
                        if (pair
                                && List.of("unknown-host", "missing-ca-file", "plain-to-tls")
                                        .contains(id)) {
                            continue;
                        }
                        record.accept(
                                id + "/" + transport + "/" + request + (pair ? "/pair" : ""),
                                () -> cell(row, transport, request, pair));
                    }
                }
            }
        }
        for (String transport : List.of("http", "native", "native-async", "stream")) {
            record.accept("come-back/" + transport, () -> comeBack(transport));
        }
        record.accept("stream-end/retryable", () -> streamEnd(true));
        record.accept("stream-end/final", () -> streamEnd(false));
        System.out.println("transport errors: " + failed.size() + " of " + cells[0] + " cells red");
        assertTrue(failed.isEmpty(), failed.size() + " of " + cells[0] + " cells red:\n" + String.join("\n", failed));
    }
}
