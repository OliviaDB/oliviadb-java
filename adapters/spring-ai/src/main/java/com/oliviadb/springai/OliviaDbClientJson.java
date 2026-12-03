// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.springai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.Map;

final class OliviaDbClientJson {
    private static final ObjectMapper JSON = new ObjectMapper();

    private OliviaDbClientJson() {}

    @SuppressWarnings("unchecked")
    static Map<String, Object> toMap(JsonNode n) {
        if (n == null || n.isMissingNode() || n.isNull()) {
            return new LinkedHashMap<>();
        }
        return JSON.convertValue(n, LinkedHashMap.class);
    }
}
