// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring;

import org.springframework.boot.SpringBootVersion;
import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent;
import org.springframework.context.ApplicationListener;

/**
 * Stops an application that runs the Spring Boot 3 starter on another line of Spring Boot with a
 * message that names the right artifact (OliviaDB/oliviadb#135, #681). This module is built against
 * Spring Boot 3.5 (its auto-configurations use the actuator packages of Boot 3); on Boot 4 they
 * would fail while loading, with errors about classes that moved. Registered in {@code
 * META-INF/spring.factories}, so that it runs before the auto-configurations are loaded. The
 * Boot 4 module has its own version of this class.
 */
public final class BootVersionCheck implements ApplicationListener<ApplicationEnvironmentPreparedEvent> {
    @Override
    public void onApplicationEvent(ApplicationEnvironmentPreparedEvent event) {
        check(SpringBootVersion.getVersion());
    }

    /** Throws when {@code version} (as {@link SpringBootVersion#getVersion()} gives it) is not 3.5 or later 3.x; null passes. */
    static void check(String version) {
        if (version == null) {
            return;
        }
        int major;
        int minor;
        try {
            String[] parts = version.split("[.\\-]");
            major = Integer.parseInt(parts[0]);
            minor = parts.length > 1 ? Integer.parseInt(parts[1]) : 0;
        } catch (NumberFormatException e) {
            return;
        }
        if (major > 3) {
            throw new IllegalStateException("oliviadb-spring-boot3-starter is for Spring Boot 3.5, and this"
                    + " application runs Spring Boot " + version
                    + ". Use com.olivia-db:oliviadb-spring-boot-starter for Spring Boot 4.");
        }
        if (major < 3 || minor < 5) {
            throw new IllegalStateException("oliviadb-spring-boot3-starter needs Spring Boot 3.5 or later 3.x, and"
                    + " this application runs Spring Boot " + version + ". Upgrade Spring Boot, or use the client"
                    + " without the starter (OliviaDbClient and the generated Db class need no Spring).");
        }
    }
}
