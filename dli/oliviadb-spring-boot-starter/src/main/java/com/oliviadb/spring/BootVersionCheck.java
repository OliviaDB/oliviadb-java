// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring;

import org.springframework.boot.SpringBootVersion;
import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent;
import org.springframework.context.ApplicationListener;

/**
 * Stops an application that runs the starter on Spring Boot 3.x with a message that names the Boot 3
 * artifact ({@code oliviadb-spring-boot3-starter}, OliviaDB/oliviadb#681). The
 * starter is built on Spring Boot 4.2 (its auto-configurations use the Boot 4 modules {@code
 * spring-boot-transaction}, {@code spring-boot-health}, ...); on 3.x it would fail while loading them,
 * with errors about classes that do not exist there (OliviaDB/oliviadb#135). The Boot 3 build of
 * these sources (oliviadb-spring-boot3-starter) has its own version of this class. Registered in {@code
 * META-INF/spring.factories}, the one registration both Boot generations read, so that it runs
 * before the auto-configurations are loaded.
 */
public final class BootVersionCheck implements ApplicationListener<ApplicationEnvironmentPreparedEvent> {
    /** The first major version of Spring Boot the starter runs on. */
    static final int MINIMUM_MAJOR = 4;

    @Override
    public void onApplicationEvent(ApplicationEnvironmentPreparedEvent event) {
        check(SpringBootVersion.getVersion());
    }

    /** Throws when {@code version} (as {@link SpringBootVersion#getVersion()} gives it) is older than 4; null passes. */
    static void check(String version) {
        if (version == null) {
            return;
        }
        int major;
        try {
            major = Integer.parseInt(version.split("[.\\-]")[0]);
        } catch (NumberFormatException e) {
            return;
        }
        if (major < MINIMUM_MAJOR) {
            throw new IllegalStateException("The OliviaDB Spring Boot starter needs Spring Boot " + MINIMUM_MAJOR
                    + ".2 or later, and this application runs Spring Boot " + version
                    + ". Use com.olivia-db:oliviadb-spring-boot3-starter for Spring Boot 3.5, upgrade Spring Boot, or use"
                    + " the client without the starter (OliviaDbClient and the generated Db class need no Spring).");
        }
    }
}
