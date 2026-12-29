// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.schema;

import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The profile statements of the schema language, checked when the schema is written so that a
 * typing slip is reported by the program that declares it and not by the server at its start.
 */
final class ProfileSettings {
    private record Form(String after, String shown) {}

    private static final Map<String, Form> FORMS = Map.ofEntries(
            Map.entry(
                    "identity",
                    new Form(
                            "\\s+(?:`[^`]*`|[A-Za-z_#@$][A-Za-z0-9_#@$-]*)\\s+(?:`[^`]*`|[A-Za-z_#@$][A-Za-z0-9_#@$-]*)\\s+\"(?:[^\"\\\\]|\\\\.)*\"",
                            "identity KIND ATTRIBUTE \"VALUE\"")),
            Map.entry("mode", new Form("\\s+(?:enforce|observe)", "mode enforce|observe")),
            Map.entry(
                    "consistency",
                    new Form(
                            "\\s+(?:strong|follower(?:\\s+max_lag\\s+[0-9]+(?:ms|s|min|m|h|d|w|y))?)(?:\\s*,\\s*as_of\\s+allowed)?",
                            "consistency strong|follower [max_lag DURATION][, as_of allowed]")),
            Map.entry(
                    "txn",
                    new Form(
                            "\\s+scope\\s+(?:aggregate|cross(?:\\s+max\\s+(?:[2-9]|[1-9][0-9]+)\\s+records)?(?:\\s+on\\s*\\(\\s*(?:`[^`]*`|[A-Za-z_#@$][A-Za-z0-9_#@$-]*)(?:\\s*,\\s*(?:`[^`]*`|[A-Za-z_#@$][A-Za-z0-9_#@$-]*))*\\s*\\))?)",
                            "txn scope aggregate | txn scope cross [max N records] [on (A, B)], N at least 2")),
            Map.entry("purpose", new Form("\\s+\"(?:[^\"\\\\]|\\\\.)*\"", "purpose \"TEXT\"")),
            Map.entry(
                    "idempotency",
                    new Form("\\s+keep\\s+[0-9]+(?:ms|s|min|m|h|d|w|y)", "idempotency keep DURATION (1h, 7d)")),
            Map.entry(
                    "rows",
                    new Form(
                            "\\s+\\S+\\s+(?:all|via\\s+(?:`[^`]*`|[A-Za-z_#@$][A-Za-z0-9_#@$-]*)|where\\s+(?:`[^`]*`|[A-Za-z_#@$][A-Za-z0-9_#@$-]*)\\s*(?:=|!=|\\bin\\b)\\s*\\S.*)",
                            "rows TYPE all | rows TYPE via FIELD | rows TYPE where FIELD =|!=|in VALUES")),
            Map.entry(
                    "mask",
                    new Form(
                            "\\s+\\S+\\s+(?:redact|token|partial\\s*\\(\\s*[0-9]+\\s*(?:,\\s*fixed\\s*)?\\))",
                            "mask TYPE.FIELD redact|token|partial(N)|partial(N, fixed)")),
            Map.entry(
                    "pii",
                    new Form(
                            "\\s+masked(?:\\s+on\\s+(?:`[^`]*`|[A-Za-z_#@$][A-Za-z0-9_#@$-]*)(?:\\s*,\\s*(?:`[^`]*`|[A-Za-z_#@$][A-Za-z0-9_#@$-]*))*)?",
                            "pii masked [on AGGREGATE, ...]")),
            Map.entry(
                    "approve",
                    new Form(
                            "\\s+proposals\\s+of\\s+(?:`[^`]*`|[A-Za-z_#@$][A-Za-z0-9_#@$-]*)(?:\\s*,\\s*(?:`[^`]*`|[A-Za-z_#@$][A-Za-z0-9_#@$-]*))*",
                            "approve proposals of PROFILE, ...")),
            Map.entry("quota", new Form("\\s+[0-9]+\\s+calls\\s*/\\s*(?:s|min|h)", "quota N calls/s|min|h")),
            Map.entry("ims", new Form("\\s*\\{[\\s\\S]*\\}", "ims { ... }")));
    private static final Set<String> GRANTS =
            Set.of("get", "list", "range", "update", "insert", "delete", "lookup", "search", "watch", "propose");
    private static final Pattern COMMENT = Pattern.compile("(\"(?:[^\"\\\\]|\\\\.)*\")|//[^\\n]*");
    private static final Pattern WORD = Pattern.compile("^[a-z_]*");

    private ProfileSettings() {}

    /** Refuses a grant whose path ends wrong for its verb, in the server's words. */
    static void checkGrant(String profile, String text) {
        String[] words = COMMENT.matcher(text).replaceAll("$1").strip().split("\\s+");
        int at = "propose".equals(words[0]) ? 1 : 0;
        if (words.length < at + 2) {
            return;
        }
        String verb = words[at];
        String path = words[at + 1];
        String last = path.substring(path.lastIndexOf('/') + 1);
        boolean key = "*".equals(last) || (last.length() > 2 && last.startsWith("{") && last.endsWith("}"));
        String why;
        if (Set.of("get", "update", "delete").contains(verb) && !key && !"**".equals(last)) {
            why = "names one node: end the path with a key ({name} or *)";
        } else if (Set.of("list", "range", "insert").contains(verb) && (key || "**".equals(last))) {
            why = "names a type of nodes: end the path with a type";
        } else {
            return;
        }
        throw new SchemaException("profile " + profile + ": " + verb + " " + path + ": " + verb + " " + why);
    }

    static void check(String profile, String text) {
        String bare = COMMENT.matcher(text).replaceAll("$1").strip();
        var first = WORD.matcher(bare);
        String word = first.find() ? first.group() : "";
        if (GRANTS.contains(word)) {
            checkGrant(profile, text);
            return;
        }
        String where = "profile " + profile + ": setting \"" + text + "\": ";
        Form form = FORMS.get(word);
        if (form == null) {
            throw new SchemaException(where
                    + "a setting starts with identity, mode, consistency, txn scope, purpose, idempotency, "
                    + "rows, mask, pii masked, approve proposals, quota or ims");
        }
        if (!Pattern.matches(word + form.after(), bare)) {
            throw new SchemaException(where + "write it as " + form.shown());
        }
    }
}
