// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Settings of a DL/I server for {@link OliviaDbSystem#connect}: the API key (or a file holding it), TLS's
 * CA file and server name, the store when the server serves several (spec/dli-programs.md, section 2).
 */
public final class ConnectOptions {
    private final Map<String, String> m = new LinkedHashMap<>();

    /** Sets the API key or bearer token secret. */
    public ConnectOptions key(String v) {
        m.put("key", v);
        return this;
    }

    /** Sets the path to a file containing the API key or bearer token. */
    public ConnectOptions keyFile(String v) {
        m.put("key_file", v);
        return this;
    }

    /** Sets the path to a PEM certificate authority bundle for TLS verification. */
    public ConnectOptions caFile(String v) {
        m.put("ca_file", v);
        return this;
    }

    /** Sets the expected TLS server name (SNI / certificate hostname). */
    public ConnectOptions serverName(String v) {
        m.put("server_name", v);
        return this;
    }

    /** Sets the target store name on the remote DL/I server. */
    public ConnectOptions store(String v) {
        m.put("store", v);
        return this;
    }

    String json() {
        StringBuilder b = new StringBuilder("{");
        for (Map.Entry<String, String> e : m.entrySet()) {
            if (b.length() > 1) {
                b.append(", ");
            }
            b.append(quote(e.getKey())).append(": ").append(quote(e.getValue()));
        }
        return b.append('}').toString();
    }

    private static String quote(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            if (c == '"' || c == '\\') {
                b.append('\\').append(c);
            } else if (c < 0x20) {
                b.append(String.format("\\u%04x", (int) c));
            } else {
                b.append(c);
            }
        }
        return b.append('"').toString();
    }
}
