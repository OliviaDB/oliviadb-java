// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Says once per host that the credential goes unencrypted, unless it stays on this machine. */
final class ClearText {
    private static final System.Logger LOG = System.getLogger("com.oliviadb.client");
    private static final Set<String> WARNED = ConcurrentHashMap.newKeySet();

    private ClearText() {}

    static void warn(String host) {
        String h = host.replaceAll("^\\[|\\]$", "").toLowerCase(Locale.ROOT);
        boolean local = "localhost".equals(h)
                || h.endsWith(".localhost")
                || "::1".equals(h)
                || "0:0:0:0:0:0:0:1".equals(h)
                || h.matches("127(\\.\\d{1,3}){3}");
        if (!local && WARNED.add(h)) {
            LOG.log(
                    System.Logger.Level.WARNING,
                    "the connection to {0} is not encrypted: the API key or token and the data can be read on the way;"
                            + " use https:// (native protocol: connectTls)",
                    host);
        }
    }
}
