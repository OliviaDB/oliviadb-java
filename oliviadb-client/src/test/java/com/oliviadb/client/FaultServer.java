// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;

/**
 * A small server that fails on purpose, one way per instance: the faults of the spec's {@code
 * transport-errors.md}, over HTTP and the native protocol.
 */
final class FaultServer implements AutoCloseable {
    static final String DETAIL = "fault server says no";

    final int port;
    final AtomicInteger connections = new AtomicInteger();
    final AtomicInteger requests = new AtomicInteger();
    private final ServerSocket server;
    private final String fault;
    private final boolean nativeProtocol;
    private final SSLContext tls;

    FaultServer(String fault, boolean nativeProtocol, SSLContext tls, int port) throws IOException {
        this.fault = fault;
        this.nativeProtocol = nativeProtocol;
        this.tls = tls;
        server = new ServerSocket();
        server.setReuseAddress(true);
        server.bind(new InetSocketAddress("127.0.0.1", port));
        this.port = server.getLocalPort();
        daemon(() -> {
            while (!server.isClosed()) {
                try {
                    Socket s = server.accept();
                    connections.incrementAndGet();
                    daemon(() -> serve(s));
                } catch (IOException e) {
                    return;
                }
            }
        });
    }

    private static void daemon(Runnable r) {
        Thread t = new Thread(r, "fault-server");
        t.setDaemon(true);
        t.start();
    }

    @Override
    public void close() throws IOException {
        server.close();
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Reads until the peer closes, so that what was written is not lost to a reset. */
    private static void drain(Socket s) throws IOException {
        s.shutdownOutput();
        s.setSoTimeout(1000);
        s.getInputStream().readAllBytes();
    }

    private void serve(Socket plain) {
        try (plain) {
            plain.setSoTimeout(8000);
            byte[] first = new byte[4096];
            switch (fault) {
                case "setup-timeout" -> sleep(4000);
                case "closed-in-setup" -> {
                    plain.getInputStream().read(first, 0, 1);
                    plain.setSoLinger(true, 0);
                }
                case "tls-to-plain" -> {
                    plain.getInputStream().read(first);
                    write(
                            plain.getOutputStream(),
                            "HTTP/1.1 400 Bad Request\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
                    drain(plain);
                }
                case "plain-to-tls" -> {
                    plain.getInputStream().read(first);
                    plain.getOutputStream().write(new byte[] {0x15, 0x03, 0x03, 0x00, 0x02, 0x02, 0x32});
                    drain(plain);
                }
                default -> {
                    Socket s = plain;
                    if (tls != null) {
                        SSLSocket ssl =
                                (SSLSocket) tls.getSocketFactory().createSocket(plain, null, plain.getPort(), true);
                        ssl.setUseClientMode(false);
                        if (nativeProtocol) {
                            var p = ssl.getSSLParameters();
                            p.setApplicationProtocols(new String[] {"oliviadb/1"});
                            ssl.setSSLParameters(p);
                        }
                        ssl.startHandshake();
                        s = ssl;
                    }
                    if (nativeProtocol) {
                        talkNative(s);
                    } else {
                        talkHttp(s);
                    }
                }
            }
        } catch (IOException ignored) {
            // the client went away
        }
    }

    private static void write(OutputStream out, String text) throws IOException {
        out.write(text.getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    private static String problem(int status, boolean retryable, String kind) {
        return "{\"type\":\"https://olivia-db.com/problems/" + kind + "\",\"status\":" + status + ",\"detail\":\""
                + DETAIL + "\",\"retryable\":" + retryable + "}";
    }

    private record Answer(int status, boolean retryable, String kind) {}

    private Answer answer() {
        return switch (fault) {
            case "refused-credential" -> new Answer(401, false, "unauthorized");
            case "503-retry-after", "503-bare", "lost-then-503", "504-then-503" -> new Answer(503, true, "unavailable");
            // "lost-then-503-final": the first copy of a request gets no answer, the next one this
            case "503-final", "lost-then-503-final" -> new Answer(503, false, "unavailable");
            default -> new Answer(404, false, "not-found");
        };
    }

    private static String line(InputStream in) throws IOException {
        var b = new ByteArrayOutputStream();
        for (int c = in.read(); c != '\n'; c = in.read()) {
            if (c < 0) {
                return null;
            }
            if (c != '\r') {
                b.write(c);
            }
        }
        return b.toString(StandardCharsets.UTF_8);
    }

    private void respond(OutputStream out, int status, String body, String headers) throws IOException {
        write(
                out,
                "HTTP/1.1 " + status + " X\r\nContent-Type: application/json\r\nContent-Length: "
                        + body.getBytes(StandardCharsets.UTF_8).length + "\r\n" + headers + "\r\n" + body);
    }

    private void talkHttp(Socket s) throws IOException {
        InputStream in = new java.io.BufferedInputStream(s.getInputStream());
        OutputStream out = s.getOutputStream();
        while (true) {
            String request = line(in);
            if (request == null) {
                return;
            }
            int length = 0;
            for (String h = line(in); h != null && !h.isEmpty(); h = line(in)) {
                if (h.toLowerCase(java.util.Locale.ROOT).startsWith("content-length:")) {
                    length = Integer.parseInt(h.substring(15).trim());
                }
            }
            in.readNBytes(length);
            if (request.contains(" /v1/capabilities")) {
                respond(out, 200, "{\"features\":[]}", "");
                continue;
            }
            int seq = requests.incrementAndGet();
            if (seq == 1 && ("lost-then-503-final".equals(fault) || "lost-then-503".equals(fault))) {
                return;
            }
            if (seq == 1 && "504-then-503".equals(fault)) {
                respond(
                        out,
                        504,
                        "{\"type\":\"https://olivia-db.com/problems/outcome-unknown\",\"status\":504,"
                                + "\"detail\":\"committed on this node, not confirmed by the standby\","
                                + "\"retryable\":true}",
                        "Retry-After-Ms: 10\r\n");
                continue;
            }
            if ("504-then-503".equals(fault) || "lost-then-503".equals(fault)) {
                respond(
                        out,
                        503,
                        "{\"type\":\"https://olivia-db.com/problems/unavailable\",\"status\":503,"
                                + "\"detail\":\"standby behind: durable writes blocked\",\"retryable\":true}",
                        "Retry-After-Ms: 10\r\n");
                continue;
            }
            switch (fault) {
                case "reset-after-send" -> {
                    return;
                }
                case "timeout-after-send" -> {
                    sleep(4000);
                    return;
                }
                case "stream-error-retryable", "stream-error-final" -> {
                    String p = fault.endsWith("retryable")
                            ? problem(503, true, "shutting-down")
                            : problem(401, false, "unauthorized");
                    write(
                            out,
                            "HTTP/1.1 200 X\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n"
                                    + "event: started\ndata: {\"position\":\"1\"}\n\nevent: error\ndata: " + p
                                    + "\n\n");
                    return;
                }
                default -> {
                    Answer a = answer();
                    respond(
                            out,
                            a.status(),
                            problem(a.status(), a.retryable(), a.kind()),
                            "503-retry-after".equals(fault) ? "Retry-After: 1\r\n" : "");
                }
            }
        }
    }

    private static void frame(OutputStream out, int opcode, int stream, byte[] body) throws IOException {
        ByteBuffer f = ByteBuffer.allocate(10 + body.length);
        f.putInt(6 + body.length)
                .put((byte) opcode)
                .put((byte) 0)
                .putInt(stream)
                .put(body);
        out.write(f.array());
        out.flush();
    }

    private void error(OutputStream out, int stream) throws IOException {
        Answer a = answer();
        errorRaw(out, stream, a.status(), problem(a.status(), a.retryable(), a.kind()));
    }

    private void errorRaw(OutputStream out, int stream, int status, String json) throws IOException {
        byte[] p = json.getBytes(StandardCharsets.UTF_8);
        var body = new ByteArrayOutputStream();
        body.write(status >> 8);
        body.write(status & 0xFF);
        int n = p.length;
        while (n >= 128) {
            body.write((n & 0x7F) | 0x80);
            n >>= 7;
        }
        body.write(n);
        body.write(p);
        frame(out, 0x14, stream, body.toByteArray());
    }

    /** {@code {opcode, stream}} of the next frame, or null. */
    private static int[] read(DataInputStream in) throws IOException {
        int n = in.readInt();
        if (n < 6 || n > 1 << 20) {
            return null;
        }
        byte[] f = in.readNBytes(n);
        return f.length < n
                ? null
                : new int[] {f[0] & 0xFF, ByteBuffer.wrap(f, 2, 4).getInt()};
    }

    private void talkNative(Socket s) throws IOException {
        DataInputStream in = new DataInputStream(s.getInputStream());
        OutputStream out = s.getOutputStream();
        if (read(in) == null || read(in) == null) {
            return;
        }
        if ("refused-credential".equals(fault)) {
            error(out, 1);
            drain(s);
            return;
        }
        var ready = new ByteArrayOutputStream();
        ready.write(new byte[] {0, 1, 5});
        ready.write("fault".getBytes(StandardCharsets.UTF_8));
        ready.write(ByteBuffer.allocate(4).putInt(1 << 20).array());
        ready.write(0);
        frame(out, 0x02, 1, ready.toByteArray());
        frame(out, 0x04, 1, new byte[] {1, 't', 1, 'p'});
        for (int[] f = read(in); f != null; f = read(in)) {
            if (f[0] != 0x10) {
                continue;
            }
            int seq = requests.incrementAndGet();
            if (seq == 1 && ("lost-then-503-final".equals(fault) || "lost-then-503".equals(fault))) {
                return;
            }
            if (seq == 1 && "504-then-503".equals(fault)) {
                errorRaw(
                        out,
                        f[1],
                        504,
                        "{\"type\":\"https://olivia-db.com/problems/outcome-unknown\",\"status\":504,"
                                + "\"detail\":\"committed on this node, not confirmed by the standby\","
                                + "\"retryable\":true}");
                continue;
            }
            if ("504-then-503".equals(fault) || "lost-then-503".equals(fault)) {
                errorRaw(
                        out,
                        f[1],
                        503,
                        "{\"type\":\"https://olivia-db.com/problems/unavailable\",\"status\":503,"
                                + "\"detail\":\"standby behind: durable writes blocked\",\"retryable\":true}");
                continue;
            }
            switch (fault) {
                case "reset-after-send" -> {
                    return;
                }
                case "timeout-after-send" -> {
                    // Never answered; the connection stays.
                }
                default -> error(out, f[1]);
            }
        }
    }
}
