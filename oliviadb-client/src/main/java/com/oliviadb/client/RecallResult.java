// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.List;

/** Memory context for a query: canonical text with refs, the pack handle, its items. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record RecallResult(String text, String pack, int tokens, String prefix_hash, List<Item> items) {
    /** One recalled episode, fact, or digest reference within {@link RecallResult#items()}. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Item(String ref, String kind, int tokens) {}
}
