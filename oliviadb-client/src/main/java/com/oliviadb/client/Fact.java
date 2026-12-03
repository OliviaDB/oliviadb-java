// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import com.fasterxml.jackson.annotation.JsonInclude;

/** A fact to remember: entity, attribute, value (and optionally when it became valid, ms). */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record Fact(String entity, String attr, String value, Long valid_from) {
    public Fact(String entity, String attr, String value) {
        this(entity, attr, value, null);
    }
}
