// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/**
 * A frame longer than the connection accepts is refused at its header, before its body arrives
 * (spec native-protocol.md section 2, "The length a client accepts"; OliviaDB/oliviadb#968),
 * against an in-process server that announces a length and sends no body.
 */
class NativeFrameLengthTest {
    private static final int MIB = 1 << 20;
    private static final int ROWS = 0x12;
    private static final int JSON = 0x13;
    private static final int CHANGE = 0x15;

    /** The header of a frame of {@code size} bytes in all, with no body. */
    private static byte[] header(int op, int stream, long size) {
        return ByteBuffer.allocate(10)
                .putInt((int) (size - 4))
                .put((byte) op)
                .put((byte) 0)
                .putInt(stream)
                .array();
    }

    /** Answers one handshake with {@code maxFrame} and the first request with a bare header. */
    private static int server(int maxFrame, int op, long size) throws IOException {
        ServerSocket ss = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        Thread t = new Thread(() -> {
            try (ss;
                    Socket s = ss.accept()) {
                s.setSoTimeout(30_000);
                DataInputStream in = new DataInputStream(s.getInputStream());
                OutputStream out = s.getOutputStream();
                NativeFailuresTest.readFrame(in);
                NativeFailuresTest.readFrame(in);
                byte[] ready = {0, 1, 4, 't', 'e', 's', 't', 0, 0, 0, 0, 0};
                ByteBuffer.wrap(ready).putInt(7, maxFrame);
                out.write(NativeFailuresTest.frame(0x02, 1, ready));
                out.write(NativeFailuresTest.frame(0x04, 1, new byte[] {1, 't', 1, 'p'}));
                out.flush();
                int[] request = NativeFailuresTest.readFrame(in);
                out.write(header(op, request[1], size));
                out.flush();
                in.read(); // until the client closes
            } catch (IOException e) {
                // the test ended
            }
        });
        t.setDaemon(true);
        t.start();
        return ss.getLocalPort();
    }

    private static void refused(int maxFrame, int op, long size) throws IOException {
        NativeClient c = NativeClient.connectTcp("127.0.0.1", server(maxFrame, op, size), "token", "k")
                .keepalive(null);
        try (c) {
            Throwable e = assertThrows(RuntimeException.class, () -> c.get("Acct/A00001", java.util.Map.of()));
            assertTrue(String.valueOf(e.getMessage()).contains("max_frame"), e.toString());
        }
    }

    @Test
    void aFrameAboveMaxFrameIsRefusedAtItsHeader() {
        org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(Duration.ofSeconds(20), () -> {
            refused(MIB, JSON, MIB + 1);
            refused(4 * MIB, JSON, 4L * MIB + 1);
            refused(MIB, ROWS, 0xFFFF_FFFFL);
            // A server's smaller max_frame does not go below the default.
            refused(4096, JSON, MIB + 1);
            // A CHANGE and a result's last ROWS frame may be four times as long.
            refused(MIB, CHANGE, 4L * MIB + 1);
            refused(MIB, ROWS, 4L * MIB + 1);
        });
    }
}
