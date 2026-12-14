// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.jpmsapp;

import com.fasterxml.jackson.databind.JsonNode;
import com.oliviadb.client.dsl.Path;

/** Runs on the module path: the client's exported packages, Jackson's types in its API (read through "requires transitive"). */
public final class Main {
    private Main() {}

    public static void main(String[] args) throws Exception {
        Path p = Path.root("Account").level("A-1");
        JsonNode n = new com.fasterxml.jackson.databind.ObjectMapper().readTree("{\"p\":\"" + p.text() + "\"}");
        if (!"Account/A-1".equals(n.get("p").asText())) {
            throw new IllegalStateException(n.toString());
        }
        // The internal package is not exported.
        try {
            Class.forName("com.oliviadb.client.internal.Async").getMethods();
            Object o = Class.forName("com.oliviadb.client.internal.Async");
            java.lang.reflect.Method m = ((Class<?>) o).getDeclaredMethods()[0];
            m.setAccessible(true);
            throw new IllegalStateException("internal is reachable");
        } catch (java.lang.reflect.InaccessibleObjectException expected) {
            System.out.println("jpms: ok");
        }
    }
}
