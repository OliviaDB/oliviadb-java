// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import com.oliviadb.testcontainers.OliviaDbContainer;
import java.nio.file.Path;
import org.springframework.boot.testcontainers.service.connection.ContainerConnectionDetailsFactory;
import org.springframework.boot.testcontainers.service.connection.ContainerConnectionSource;

/**
 * {@link ContainerConnectionDetailsFactory} creating {@link OliviaDbConnectionDetails} for a
 * Testcontainers {@link OliviaDbContainer} annotated with {@code @ServiceConnection}.
 *
 * <p>Wires both the native protocol address and the HTTPS URL, the container's generated CA file,
 * and {@link OliviaDbContainer#defaultKey()} (the first registered key, or the principal selected
 * with {@link OliviaDbContainer#withDefaultPrincipal(String)}).
 */
class OliviaDbContainerConnectionDetailsFactory
        extends ContainerConnectionDetailsFactory<OliviaDbContainer, OliviaDbConnectionDetails> {
    OliviaDbContainerConnectionDetailsFactory() {
        super();
    }

    @Override
    protected OliviaDbConnectionDetails getContainerConnectionDetails(
            ContainerConnectionSource<OliviaDbContainer> source) {
        return new OliviaDbContainerConnectionDetails(source);
    }

    private static final class OliviaDbContainerConnectionDetails extends ContainerConnectionDetails<OliviaDbContainer>
            implements OliviaDbConnectionDetails {
        private OliviaDbContainerConnectionDetails(ContainerConnectionSource<OliviaDbContainer> source) {
            super(source);
        }

        @Override
        public String getUrl() {
            return getContainer().httpUri().toString();
        }

        @Override
        public String getNativeAddress() {
            return getContainer().nativeHost() + ":" + getContainer().nativePort();
        }

        @Override
        public String getApiKey() {
            return getContainer().defaultKey();
        }

        @Override
        public Path getCaFile() {
            return getContainer().caFile();
        }
    }
}
