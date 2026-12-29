// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.testcontainers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.dockerjava.api.command.CreateContainerCmd;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * OliviaDB/oliviadb#119: the host ports and the Docker name of the container can be given. Needs no
 * Docker: it reads the bindings the container will ask for and the {@code docker create} call it
 * will make (Docker Engine API, "Create a container": {@code name} query parameter, {@code
 * HostConfig.PortBindings}).
 */
class OliviaDbContainerNamingTest {
    private static OliviaDbContainer container() {
        return new OliviaDbContainer("ghcr.io/oliviadb/oliviadb:0.7.0");
    }

    private static List<String> created(OliviaDbContainer c) {
        var calls = new ArrayList<String>();
        CreateContainerCmd cmd = (CreateContainerCmd) Proxy.newProxyInstance(
                CreateContainerCmd.class.getClassLoader(), new Class<?>[] {CreateContainerCmd.class}, (p, m, a) -> {
                    if (m.getName().equals("withName")) {
                        calls.add((String) a[0]);
                    }
                    return p;
                });
        c.getCreateContainerCmdModifiers().forEach(mod -> mod.modify(cmd));
        return calls;
    }

    @Test
    void thePortsCanBeGiven() {
        var c = container().withPorts(21100, 21101);
        assertEquals(21100, c.httpUri().getPort());
        assertEquals(21101, c.nativePort());
        assertEquals(
                List.of("127.0.0.1:21100:8443/tcp", "127.0.0.1:21101:7655/tcp"),
                c.getPortBindings().stream().sorted().toList());
    }

    @Test
    void theHostPortsComeFromTheGivenRange() {
        for (int i = 0; i < 20; i++) {
            var c = container().withPortRange(21100, 21200);
            assertTrue(c.httpUri().getPort() >= 21100 && c.httpUri().getPort() < 21200);
            assertTrue(c.nativePort() >= 21100 && c.nativePort() < 21200);
            assertTrue(c.httpUri().getPort() != c.nativePort());
        }
    }

    /** OliviaDB/oliviadb#275: a port that is only bound makes the HTTP wait strategy warn on every start. */
    @Test
    void thePortsAreExposedAsWellAsBound() {
        for (var c : List.of(
                container(), container().withPorts(21100, 21101), container().withPortRange(21100, 21200))) {
            assertEquals(
                    List.of(7655, 8443), c.getExposedPorts().stream().sorted().toList(), "exposed once each");
        }
    }

    /** OliviaDB/oliviadb#275: the connection of {@code @ServiceConnection} can be a fresh tenant. */
    @Test
    void theConnectionCanBeAFreshTenant() {
        var plain = container().withKey("sdk-agent", java.util.Map.of());
        assertEquals(null, plain.connectionTenant());
        var c = container().withKey("sdk-agent", java.util.Map.of()).withFreshTenantConnection("sdk-agent");
        var t = c.connectionTenant();
        assertEquals("sdk-agent", t.principal());
        assertTrue(!t.token().isEmpty());
        assertEquals(t, c.connectionTenant(), "one tenant for the whole connection");
        assertTrue(!t.tenant().equals(c.freshTenant("sdk-agent").tenant()));
    }

    @Test
    void theNameReachesDockerCreate() {
        assertEquals(List.of(), created(container()), "no name unless one is given");
        assertEquals(List.of("ledger-it-1"), created(container().withName("ledger-it-1")));
    }

    @Test
    void badPortsAndNamesAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> container().withPorts(0, 1));
        assertThrows(IllegalArgumentException.class, () -> container().withPorts(8000, 8000));
        assertThrows(IllegalArgumentException.class, () -> container().withPortRange(21100, 21101));
        assertThrows(IllegalArgumentException.class, () -> container().withName("/bad name"));
    }

    /** OliviaDB/oliviadb#359: several keys for the same principal in one tenant are accepted. */
    @Test
    void severalKeysForOnePrincipalAreAccepted() {
        var c = container()
                .withKey("teller", Map.of("branch", "B1"))
                .withKey("teller", Map.of("branch", "B2"))
                .withTenant("other")
                .withKey("teller", Map.of("branch", "B3"));
        List<String> all = c.keys("teller");
        assertEquals(3, all.size());
        assertNotEquals(all.get(0), all.get(1));
        assertNotEquals(all.get(1), all.get(2));
        // Old calls keep their meaning: key(principal) returns the first registered key.
        assertEquals(all.get(0), c.key("teller"));
        assertEquals(List.of(all.get(0), all.get(1)), c.keys("test", "teller"));
        assertEquals(all.get(0), c.key("test", "teller"));
        assertEquals(List.of(all.get(2)), c.keys("other", "teller"));
        assertEquals(all.get(2), c.key("other", "teller"));
        assertThrows(IllegalArgumentException.class, () -> c.keys("missing"));
        assertThrows(IllegalArgumentException.class, () -> c.keys("missing-tenant", "teller"));
        String cfg = c.config();
        assertTrue(cfg.contains("\"branch\":\"B1\""), cfg);
        assertTrue(cfg.contains("\"branch\":\"B2\""), cfg);
        assertTrue(cfg.contains("\"branch\":\"B3\""), cfg);
    }

    /** OliviaDB/oliviadb#359: several schema files are joined in order instead of overwriting. */
    @Test
    void severalSchemasAreJoinedInOrder(@TempDir Path dir) throws Exception {
        String baseText = "schema s version 1\naggregate A { key id: string(8) }\n";
        String extraText = "profile extra for service \"teller\" { get A/{id} }\n";
        Path base = Files.writeString(dir.resolve("base.olv"), baseText);
        Path extra = Files.writeString(dir.resolve("extra.olv"), extraText);

        // Single-file call keeps its exact meaning.
        var single = container().withSchema(base).withKey("teller", Map.of());
        assertEquals(baseText, single.schemaText());

        // Chained calls join schemas in order.
        var chained = container().withSchema(base).withSchema(extra).withKey("teller", Map.of());
        assertEquals(baseText + "\n" + extraText, chained.schemaText());
        assertTrue(chained.config().contains("\"schema\":\"schema.olv\""));

        // Multi-argument call produces the same combined schema.
        var multi = container().withSchema(base, extra).withKey("teller", Map.of());
        assertEquals(chained.schemaText(), multi.schemaText());
    }
}
