// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client.test;

import static org.assertj.core.api.Assertions.assertThat;

import com.oliviadb.client.NativePool;
import com.oliviadb.client.dsl.Db;
import com.oliviadb.gen.sdk.sdk.Shelf;
import com.oliviadb.spring.client.OliviaDbClientAutoConfiguration;
import com.oliviadb.spring.client.OliviaDbClientHealthIndicator;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** Drop the real TLS connection and restore the listener without restarting Spring or the shared fixture. */
@EnabledIfEnvironmentVariable(named = "OLIVIADB_NATIVE_TLS", matches = "1")
class NativeRecoveryTest {
    @Test
    void theSameTypedBeanWorksAfterAnOutage() throws IOException {
        var address = System.getenv("OLIVIADB_NATIVE_ADDR").split(":");
        try (Relay initial = new Relay(0, address[0], Integer.parseInt(address[1]))) {
            int port = initial.port();
            new ApplicationContextRunner()
                    .withConfiguration(AutoConfigurations.of(OliviaDbClientAutoConfiguration.class))
                    .withPropertyValues(
                            "oliviadb.client.native-address=localhost:" + port,
                            "oliviadb.client.api-key=" + System.getenv("OLIVIADB_API_KEY"),
                            "oliviadb.client.ca-file=" + System.getenv("OLIVIADB_CA_FILE"))
                    .run(ctx -> {
                        assertThat(ctx).hasNotFailed();
                        Db db = ctx.getBean(Db.class);
                        var pool = ctx.getBean(NativePool.class);
                        var health = ctx.getBean(OliviaDbClientHealthIndicator.class);
                        assertThat(db.list(Shelf.all()).limit(1).send()).isNotNull();
                        initial.close();
                        long deadline =
                                System.nanoTime() + Duration.ofSeconds(5).toNanos();
                        while (pool.open() > 0 && System.nanoTime() < deadline) {
                            TimeUnit.MILLISECONDS.sleep(10);
                        }
                        assertThat(pool.open()).isZero();
                        assertThat(health.health().getStatus()).isEqualTo(Status.DOWN);
                        try (Relay restored = new Relay(port, address[0], Integer.parseInt(address[1]))) {
                            assertThat(db.list(Shelf.all()).limit(1).send()).isNotNull();
                            assertThat(health.health().getStatus()).isEqualTo(Status.UP);
                        }
                    });
        }
    }

    private static final class Relay implements AutoCloseable {
        private final ServerSocket listener = new ServerSocket();
        private final AtomicReference<Peers> peers = new AtomicReference<>();

        private record Peers(Socket client, Socket server) {}

        Relay(int port, String host, int target) throws IOException {
            listener.setReuseAddress(true);
            listener.bind(new InetSocketAddress("127.0.0.1", port));
            start(() -> {
                try (Socket client = listener.accept();
                        Socket server = new Socket(host, target)) {
                    peers.set(new Peers(client, server));
                    if (listener.isClosed()) {
                        return;
                    }
                    start(() -> copy(client, server));
                    copy(server, client);
                } catch (IOException ignored) {
                    // Closing a relay cuts the sockets.
                }
            });
        }

        int port() {
            return listener.getLocalPort();
        }

        private static void start(Runnable task) {
            Thread thread = new Thread(task, "native-test-relay");
            thread.setDaemon(true);
            thread.start();
        }

        private static void copy(Socket source, Socket target) {
            try {
                source.getInputStream().transferTo(target.getOutputStream());
                target.shutdownOutput();
            } catch (IOException ignored) {
                // Closing either side interrupts the transfer.
            }
        }

        @Override
        public void close() throws IOException {
            listener.close();
            Peers connections = peers.get();
            if (connections != null) {
                try (Socket client = connections.client();
                        Socket server = connections.server()) {
                    // Both ends close, including any blocked relay threads.
                }
            }
        }
    }
}
