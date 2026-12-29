// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The store's directory is damaged or incomplete ({@code corruption:} in the library's text, which names the directory
 * or file): nothing was changed. Do not try again; restore the store.
 */
public final class StoreDamagedException extends LibraryException {
    private static final Pattern NAMED = Pattern.compile("corruption: (.*?): ");

    /** The directory or file the text names, or null. */
    private final String path;

    StoreDamagedException(String message) {
        super(message, null);
        Matcher found = NAMED.matcher(message);
        boolean named =
                found.find() && (found.group(1).contains("/") || found.group(1).contains("\\"));
        this.path = named ? found.group(1) : null;
    }

    /** The directory or file of the damaged store that the text names. */
    public Optional<String> path() {
        return Optional.ofNullable(path);
    }
}
