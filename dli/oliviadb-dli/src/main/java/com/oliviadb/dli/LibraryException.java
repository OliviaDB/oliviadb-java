// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli;

import java.util.OptionalInt;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A call of the library failed, with the library's text. Two kinds have a class of their own, {@link
 * StoreDamagedException} and {@link ForbiddenException}. A DL/I call that answers with a status code is a {@link
 * DliException}, not this.
 */
public class LibraryException extends IllegalStateException {
    private static final Pattern STATUS = Pattern.compile(" \\((\\d{3})\\)$");
    private static final Pattern SCOPE = Pattern.compile("\\((oliviadb\\.[a-z_]+)\\)");

    private final Integer status;

    LibraryException(String message, Integer status) {
        super(message);
        this.status = status;
    }

    /** The HTTP status a DL/I server refused with (client mode); empty otherwise. */
    public OptionalInt status() {
        return status == null ? OptionalInt.empty() : OptionalInt.of(status);
    }

    /** The exception of a library error, by the parts of its text the server and the engine write. */
    static LibraryException of(String message) {
        if (message.contains("corruption: ")) {
            return new StoreDamagedException(message);
        }
        Matcher found = STATUS.matcher(message);
        Integer status = found.find() ? Integer.valueOf(found.group(1)) : null;
        if (status != null && status == 403) {
            Matcher scope = SCOPE.matcher(message);
            return new ForbiddenException(message, scope.find() ? scope.group(1) : null);
        }
        return new LibraryException(message, status);
    }
}
