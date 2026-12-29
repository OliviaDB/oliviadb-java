// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.security.oauth2.client.AuthorizedClientServiceOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.InMemoryOAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;

/**
 * The token from Spring Security's OAuth2 client: with {@code oliviadb.client.oauth2-registration-id} the client
 * credentials grant of that registration gives it, one request of the token endpoint each time the OliviaDB client needs
 * a new token.
 */
@AutoConfiguration(before = OliviaDbClientAutoConfiguration.class)
@ConditionalOnClass(ClientRegistrationRepository.class)
@ConditionalOnProperty("oliviadb.client.oauth2-registration-id")
public class OliviaDbOAuth2AutoConfiguration {
    /** Creates an {@link OliviaDbTokenSupplier} fetching OAuth2 {@code client_credentials} tokens for the configured registration id. */
    @Bean
    @ConditionalOnMissingBean
    public OliviaDbTokenSupplier oliviaDbTokenSupplier(
            ObjectProvider<ClientRegistrationRepository> registrations,
            org.springframework.core.env.Environment environment) {
        String id = environment.getRequiredProperty("oliviadb.client.oauth2-registration-id");
        ClientRegistrationRepository repository = registrations.getIfAvailable();
        if (repository == null || repository.findByRegistrationId(id) == null) {
            throw new IllegalStateException("oliviadb.client.oauth2-registration-id=" + id
                    + ": there is no such registration (spring.security.oauth2.client.registration." + id + ".*)");
        }
        var request = OAuth2AuthorizeRequest.withClientRegistrationId(id)
                .principal("oliviadb")
                .build();
        return () -> {
            // A manager of its own each time: a kept one would give the token the server has just refused.
            var manager = new AuthorizedClientServiceOAuth2AuthorizedClientManager(
                    repository, new InMemoryOAuth2AuthorizedClientService(repository));
            OAuth2AuthorizedClient authorized = manager.authorize(request);
            if (authorized == null) {
                throw new IllegalStateException("registration " + id + " gave no token: a client credentials grant?");
            }
            return authorized.getAccessToken().getTokenValue();
        };
    }
}
