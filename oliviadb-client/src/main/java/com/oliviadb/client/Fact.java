// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * A fact to remember: entity, attribute, value (and optionally when it became valid, ms).
 *
 * {@snippet :
 * import com.oliviadb.client.Fact;
 * import com.oliviadb.client.OliviaDbClient;
 * import java.net.URI;
 * import java.util.List;
 * try (OliviaDbClient client = OliviaDbClient.builder(URI.create("https://localhost:8443"))
 *         .apiKey("dev-key")
 *         .build()) {
 *     Fact f = new Fact("cust:1", "tier", "gold");
 *     client.remember("thread-1", "Upgraded to gold", "step-2", List.of("cust:1"), List.of(f));
 *     client.recall("gold tier", 500);
 * }
 * }
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record Fact(String entity, String attr, String value, Long valid_from) {
    /** Creates a fact without an explicit {@code valid_from} timestamp. */
    public Fact(String entity, String attr, String value) {
        this(entity, attr, value, null);
    }
}
