// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * A node with a masked field (tools/sdk.olv: {@code Account.secret}) is not put back as it was read:
 * the server answers 422 {@code masked-value} naming the field, whether the replacement sends the
 * mask or leaves the field out; a PATCH of the other fields is the way out.
 */
@EnabledIfEnvironmentVariable(named = "OLIVIADB_SERVER_URL", matches = ".+")
class MaskedWriteBackTest {
    static ObjectNode body(ObjectNode fields) {
        ObjectNode b = OliviaDbClient.JSON.createObjectNode();
        b.set("fields", fields);
        return b;
    }

    static ObjectNode fields() {
        return OliviaDbClient.JSON.createObjectNode();
    }

    @Test
    void aMaskedFieldIsNotWrittenBack() {
        var builder = OliviaDbClient.builder(URI.create(System.getenv("OLIVIADB_SERVER_URL")))
                .apiKey(System.getenv("OLIVIADB_API_KEY"));
        String ca = System.getenv("OLIVIADB_CA_FILE");
        if (ca != null && !ca.isEmpty()) {
            builder.caFile(Path.of(ca));
        }
        try (OliviaDbClient client = builder.build()) {
            String path =
                    "/v1/aggregates/Account/a" + UUID.randomUUID().toString().substring(0, 8);
            client.request("POST", path, body(fields().put("label", "one").put("secret", "s3cret-123")));
            JsonNode read = client.request("GET", path, null).get("fields");
            assertNotEquals("s3cret-123", read.get("secret").asText());

            for (ObjectNode replacement : new ObjectNode[] {
                fields().put("label", "two").put("secret", read.get("secret").asText()), fields().put("label", "two")
            }) {
                var refused =
                        assertThrows(OliviaDbException.class, () -> client.request("PUT", path, body(replacement)));
                assertEquals(422, refused.status());
                assertEquals("masked-value", refused.reason().orElse(null));
                assertEquals("secret", refused.field().orElse(null));
            }

            client.request("PATCH", path, body(fields().put("label", "three")));
            JsonNode after = client.request("GET", path, null).get("fields");
            assertEquals("three", after.get("label").asText());
            assertEquals(read.get("secret"), after.get("secret"));
        }
    }
}
