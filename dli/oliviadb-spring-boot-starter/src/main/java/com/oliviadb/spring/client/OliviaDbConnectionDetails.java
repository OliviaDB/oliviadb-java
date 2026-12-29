// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import java.nio.file.Path;
import org.springframework.boot.autoconfigure.service.connection.ConnectionDetails;

/**
 * Details required to establish a connection to an OliviaDB server (HTTP and/or native protocol
 * over TLS). Provided automatically by Spring Boot's {@code @ServiceConnection} for {@code
 * OliviaDbContainer}, or registered as a custom bean to override {@code oliviadb.client.*}.
 *
 * <p>Reference: Spring Boot Reference, Testing, "Service Connections"
 * (https://docs.spring.io/spring-boot/reference/testing/testcontainers.html#testing.testcontainers.service-connections).
 */
public interface OliviaDbConnectionDetails extends ConnectionDetails {
    /** The server's HTTP base URI (e.g. {@code https://localhost:8443}), or {@code null} when unset. */
    default String getUrl() {
        return null;
    }

    /** {@code host:port} of the server's native protocol listener, or {@code null} when unset. */
    default String getNativeAddress() {
        return null;
    }

    /** API key ({@code Authorization: Token}), or {@code null} when unset. */
    default String getApiKey() {
        return null;
    }

    /**
     * Bearer token (JWT), or {@code null} when unset. A bean of the application's own is asked again whenever the client
     * needs a new token (before a JWT's {@code exp} and after a 401), so it may give a fresh one.
     */
    default String getToken() {
        return null;
    }

    /** PEM file of the CA that signed the server's certificate, or {@code null} for JVM roots. */
    default Path getCaFile() {
        return null;
    }

    /** TLS server name (SNI) the server's certificate must carry, or {@code null} for the host. */
    default String getServerName() {
        return null;
    }
}
