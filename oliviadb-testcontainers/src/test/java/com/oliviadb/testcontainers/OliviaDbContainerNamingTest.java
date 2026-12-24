// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.testcontainers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.dockerjava.api.command.CreateContainerCmd;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * OliviaDB/oliviadb#119: the host ports and the Docker name of the container can be given. Needs no
 * Docker: it reads the bindings the container will ask for and the {@code docker create} call it
 * will make (Docker Engine API, "Create a container": {@code name} query parameter, {@code
 * HostConfig.PortBindings}).
 */
class OliviaDbContainerNamingTest {
    private static OliviaDbContainer container() {
        return new OliviaDbContainer("ghcr.io/oliviadb/oliviadb:0.6.11");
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
}
