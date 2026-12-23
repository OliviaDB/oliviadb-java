// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.*;

import java.net.InetAddress;
import java.net.ServerSocket;
import org.junit.jupiter.api.Test;

/** A failed connect of the native client is an {@code UnavailableException} (OliviaDB/oliviadb#941). */
class NativeConnectFailureTest {
    @Test
    void aClosedPortAndAResetAreRetryable() throws Exception {
        int closed;
        try (var s = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            closed = s.getLocalPort();
        }
        var refused = assertThrows(
                OliviaDbException.UnavailableException.class,
                () -> NativeClient.connectTcp("127.0.0.1", closed, "token", "k"));
        assertTrue(refused.retryable(), refused.getMessage());
        assertInstanceOf(java.io.IOException.class, refused.getCause());
        try (var server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            Thread reset = new Thread(() -> {
                try (var c = server.accept()) {
                    c.setSoLinger(true, 0);
                } catch (java.io.IOException ignored) {
                    // the test is over
                }
            });
            reset.start();
            var e = assertThrows(
                    OliviaDbException.UnavailableException.class,
                    () -> NativeClient.connectTls(
                            "127.0.0.1", server.getLocalPort(), new NativeClient.TlsOptions(), "token", "k"));
            assertTrue(e.retryable(), e.getMessage());
        }
    }
}
