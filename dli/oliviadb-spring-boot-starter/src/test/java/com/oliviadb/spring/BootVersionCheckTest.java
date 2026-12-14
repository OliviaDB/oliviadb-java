// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringBootVersion;

/** The starter refuses Spring Boot 3.x by name (OliviaDB/oliviadb#135). */
class BootVersionCheckTest {
    @Test
    void bootThreeIsRefusedWithAMessageThatSaysWhy() {
        var e = assertThrows(IllegalStateException.class, () -> BootVersionCheck.check("3.5.0"));
        assertTrue(e.getMessage().contains("Spring Boot 4.2") && e.getMessage().contains("3.5.0"), e.getMessage());
        assertThrows(IllegalStateException.class, () -> BootVersionCheck.check("3.5.7-SNAPSHOT"));
    }

    @Test
    void bootFourAndTheRunningVersionPass() {
        assertDoesNotThrow(() -> BootVersionCheck.check("4.2.0"));
        assertDoesNotThrow(() -> BootVersionCheck.check("4.0.0-RC1"));
        assertDoesNotThrow(() -> BootVersionCheck.check(SpringBootVersion.getVersion()));
    }
}
