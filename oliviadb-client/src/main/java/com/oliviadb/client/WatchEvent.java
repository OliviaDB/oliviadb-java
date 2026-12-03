// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import com.fasterxml.jackson.databind.JsonNode;

/** One change seen by a watch. */
public record WatchEvent(String id, JsonNode data) {}
