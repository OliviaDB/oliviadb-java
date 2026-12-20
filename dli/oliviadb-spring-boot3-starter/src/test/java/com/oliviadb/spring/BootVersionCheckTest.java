// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringBootVersion;

/** The Boot 3 starter refuses the lines it is not built for, by name (OliviaDB/oliviadb#681). */
class BootVersionCheckTest {
    @Test
    void bootFourIsRefusedWithTheNameOfTheBootFourStarter() {
        var e = assertThrows(IllegalStateException.class, () -> BootVersionCheck.check("4.2.0"));
        assertTrue(e.getMessage().contains("oliviadb-spring-boot-starter")
                && e.getMessage().contains("4.2.0"));
    }

    @Test
    void olderThanThreeFiveIsRefused() {
        assertThrows(IllegalStateException.class, () -> BootVersionCheck.check("3.4.13"));
        assertThrows(IllegalStateException.class, () -> BootVersionCheck.check("2.7.18"));
    }

    @Test
    void bootThreeFiveAndTheRunningVersionPass() {
        assertDoesNotThrow(() -> BootVersionCheck.check("3.5.16"));
        assertDoesNotThrow(() -> BootVersionCheck.check("3.5.0-SNAPSHOT"));
        assertDoesNotThrow(() -> BootVersionCheck.check(SpringBootVersion.getVersion()));
    }
}
