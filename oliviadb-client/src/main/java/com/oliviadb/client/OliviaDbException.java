// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;

/**
 * A problem document (RFC 9457) returned by the server, or a transport failure the client reports in
 * the same shape. Which one it is shows in the subtype, so that application code need not branch on
 * {@link #status()} numbers:
 *
 * <ul>
 *   <li>{@link NotFoundException} (404): the node, index or route does not exist;
 *   <li>{@link ConflictException} (409): a version or unique-index conflict ({@link #index()}, {@link
 *       #existing()});
 *   <li>{@link PreconditionFailedException} (412): a precondition ({@code expected_version}, {@code
 *       check}) did not hold;
 *   <li>{@link ForbiddenException} (403): the access profile refuses ({@link #grant()}, {@link
 *       #limit()}; for a transaction that crossed the profile's {@code txn scope}, {@link #scope()}
 *       and {@link #records()});
 *   <li>{@link InvalidRequestException} (400, 422): the request is wrong ({@link #field()}, {@link
 *       #target()});
 *   <li>{@link OutcomeUnknownException} (504): a write may or may not have been applied; read before
 *       you write again. Timeouts and connections lost after the request was sent come as this
 *       type too;
 *   <li>{@link UnavailableException} (503): the request was <em>not</em> applied (the server was
 *       not ready, or no connection could be made); sending it again is safe.
 * </ul>
 *
 * Any other status is a plain {@code OliviaDbException}. The extension members of the problem
 * document (core {@code docs/network-api.md}, "Problem documents") are read by {@link #index()},
 * {@link #existing()}, {@link #grant()}, {@link #limit()}, {@link #field()} and {@link #target()};
 * each is empty when the problem has no such member. {@link #problem()} is the whole document.
 */
public class OliviaDbException extends RuntimeException {
    private final int status;
    private final String type;
    private final String detail;
    private final boolean retryable;
    private final JsonNode problem;

    public OliviaDbException(int status, JsonNode problem) {
        this(status, problem, null);
    }

    public OliviaDbException(int status, JsonNode problem, Throwable cause) {
        super(
                status + " " + problem.path("type").asText("") + ": "
                        + problem.path("detail").asText(""),
                cause);
        this.status = status;
        this.problem = problem;
        this.type = problem.path("type").asText("");
        this.detail = problem.path("detail").asText("");
        this.retryable = problem.path("retryable").asBoolean(false);
    }

    /** The exception of the right subtype for a problem the server sent. */
    public static OliviaDbException of(int status, JsonNode problem) {
        if ("outcome-unknown".equals(problem.path("type").asText("")) || status == 504) {
            return new OutcomeUnknownException(status, problem, null);
        }
        return switch (status) {
            case 404 -> new NotFoundException(status, problem);
            case 409 -> new ConflictException(status, problem);
            case 412 -> new PreconditionFailedException(status, problem);
            case 403 -> new ForbiddenException(status, problem);
            case 400, 422 -> new InvalidRequestException(status, problem);
            case 503 -> new UnavailableException(status, problem, null, true);
            default -> new OliviaDbException(status, problem);
        };
    }

    public int status() {
        return status;
    }

    public String type() {
        return type;
    }

    public String detail() {
        return detail;
    }

    public boolean retryable() {
        return retryable;
    }

    /**
     * Whether this is the 403 of a read as of a version (or time) on a profile that does not say
     * {@code as_of allowed}: the read can be made again without {@code as_of} and sees the current
     * data (OliviaDB/oliviadb#252). The server's refusal names the grant in its detail ({@code
     * profile P does not allow reads as of a time (consistency ..., as_of allowed)}).
     */
    public boolean refusesAsOf() {
        return status == 403 && detail.contains("does not allow reads as of a time");
    }

    /** The whole problem document. */
    public JsonNode problem() {
        return problem;
    }

    /** The unique index of a 409 from an index. */
    public Optional<String> index() {
        return text("index");
    }

    /** The path of the node that already has the key (409 from a unique index). */
    public Optional<String> existing() {
        return text("existing");
    }

    /** The grant a 403 names (the one a listing went over). */
    public Optional<String> grant() {
        return text("grant");
    }

    /** The most nodes per call the grant gives (403 over a grant's limit). */
    public OptionalLong limit() {
        JsonNode n = problem.path("limit");
        return n.canConvertToLong() ? OptionalLong.of(n.asLong()) : OptionalLong.empty();
    }

    /**
     * The {@code txn scope} a transaction crossed ({@code aggregate}, {@code cross}, {@code
     * agent} or {@code server}): a 403 that is the signal to switch to a saga or to a profile with {@code txn scope
     * cross}, and a 413 over {@code max N records}. Empty when the problem is not about a scope.
     */
    public Optional<String> scope() {
        return text("scope");
    }

    /** The paths of the records a transaction wrote across its scope (403 over {@code txn scope}). */
    public java.util.List<String> records() {
        JsonNode n = problem.path("records");
        java.util.List<String> out = new java.util.ArrayList<>();
        if (n.isArray()) {
            for (JsonNode r : n) {
                if (r.isTextual()) {
                    out.add(r.asText());
                }
            }
        }
        return java.util.List.copyOf(out);
    }

    /** The field of a reference to a node that does not exist (422), or of a failed check (412). */
    public Optional<String> field() {
        return text("field");
    }

    /** The node a reference names that does not exist (422). */
    public Optional<String> target() {
        return text("target");
    }

    /**
     * The place of the refused operation in the transaction's {@code ops} (a single write is operation
     * 0); empty when the problem names none. Not the member {@code op} of a failed {@code check}, which is
     * the comparison (spec native-protocol.md 4.11).
     */
    public OptionalInt opIndex() {
        JsonNode n = problem.path("op_index");
        return n.isIntegralNumber() && n.canConvertToInt() && n.asInt() >= 0
                ? OptionalInt.of(n.asInt())
                : OptionalInt.empty();
    }

    /**
     * Why the server refused, in its stable word ({@code exists}, {@code unique-index}, {@code
     * referenced}, {@code changed}, ...); a word this client does not know is returned as it is. Branch on
     * the problem type and this, never on the detail.
     */
    public Optional<String> reason() {
        return text("reason");
    }

    private Optional<String> text(String member) {
        JsonNode n = problem.path(member);
        return n.isTextual() ? Optional.of(n.asText()) : Optional.empty();
    }

    /** 404: the node, index or route does not exist. */
    public static class NotFoundException extends OliviaDbException {
        NotFoundException(int status, JsonNode problem) {
            super(status, problem);
        }
    }

    /** 409: a version conflict or a unique index that already has the key. */
    public static class ConflictException extends OliviaDbException {
        ConflictException(int status, JsonNode problem) {
            super(status, problem);
        }
    }

    /** 412: a precondition of the request did not hold. */
    public static class PreconditionFailedException extends OliviaDbException {
        PreconditionFailedException(int status, JsonNode problem) {
            super(status, problem);
        }
    }

    /** 403: the access profile refuses the request. */
    public static class ForbiddenException extends OliviaDbException {
        ForbiddenException(int status, JsonNode problem) {
            super(status, problem);
        }
    }

    /** 400 or 422: the request is wrong. */
    public static class InvalidRequestException extends OliviaDbException {
        InvalidRequestException(int status, JsonNode problem) {
            super(status, problem);
        }
    }

    /**
     * The write may or may not have been applied (504, or a timeout or lost connection after the
     * request was sent). Do not send it again blindly: read the data to find out, or use a request
     * that carries its own idempotency (a check, an {@code expected_version}, a unique key).
     */
    public static class OutcomeUnknownException extends OliviaDbException {
        OutcomeUnknownException(int status, JsonNode problem, Throwable cause) {
            super(status, problem, cause);
        }

        /** The version the write is in, when the server said (it committed on one node). */
        public OptionalLong version() {
            JsonNode n = problem().path("version");
            return n.canConvertToLong() ? OptionalLong.of(n.asLong()) : OptionalLong.empty();
        }
    }

    /** 503: the request was not applied; sending it again, later or to another node, is safe. */
    public static class UnavailableException extends OliviaDbException {
        private final boolean answered;

        UnavailableException(int status, JsonNode problem, Throwable cause) {
            this(status, problem, cause, false);
        }

        UnavailableException(int status, JsonNode problem, Throwable cause, boolean answered) {
            super(status, problem, cause);
            this.answered = answered;
        }

        /** Whether the server sent this refusal (as against an error the client made itself). */
        boolean answered() {
            return answered;
        }
    }

    /**
     * A write that is committed (at {@code version}) whose answer did not carry what the caller
     * asked for (the server left the per-operation results out, {@code results_omitted}). It is
     * an {@link OutcomeUnknownException}, never retryable: the write is applied, so sending it
     * again would write twice.
     *
     * @param version the version the write committed at
     * @param detail what is missing
     * @return the exception to throw where the missing value is asked for
     */
    public static OutcomeUnknownException committedResultsUnknown(long version, String detail) {
        JsonNode p = synthetic(
                "outcome-unknown",
                "the write is committed (version " + version + ") but " + detail
                        + " (results_omitted): do not send it again, read the data back",
                false);
        ((com.fasterxml.jackson.databind.node.ObjectNode) p).put("version", version);
        return new OutcomeUnknownException(504, p, null);
    }

    static OliviaDbException outcomeUnknown(String detail, Throwable cause) {
        return new OutcomeUnknownException(504, synthetic("outcome-unknown", detail, false), cause);
    }

    static OliviaDbException unavailable(String detail, Throwable cause) {
        // A certificate the client does not trust: the handshake failed, no request reached the
        // server, and sending it again cannot help (OliviaDB/oliviadb#400).
        for (Throwable c = cause; c != null; c = c.getCause()) {
            if (isCertificateFailure(c)) {
                return new UnavailableException(
                        503,
                        synthetic(
                                "unavailable",
                                detail + " (the request did not reach the server: its certificate is not trusted;"
                                        + " pass caFile)",
                                false),
                        cause);
            }
            if (c.getCause() == c) {
                break;
            }
        }
        return new UnavailableException(503, synthetic("unavailable", detail, true), cause);
    }

    /**
     * A failure of certificate validation: a certificate or path exception, or a handshake
     * exception whose text names the validation. A reset or end of stream during the handshake is
     * a connection failure and is retryable (OliviaDB/oliviadb#685, #659).
     */
    private static boolean isCertificateFailure(Throwable c) {
        if (c instanceof java.security.cert.CertificateException
                || c instanceof java.security.cert.CertPathValidatorException
                || c instanceof java.security.cert.CertPathBuilderException) {
            return true;
        }
        if (c instanceof javax.net.ssl.SSLHandshakeException) {
            String m = c.getMessage();
            if (m == null) {
                return false;
            }
            String l = m.toLowerCase(java.util.Locale.ROOT);
            return l.contains("pkix")
                    || l.contains("certification path")
                    || l.contains("certificat")
                    || l.contains("trust")
                    || l.contains("unable to find valid")
                    || l.contains("no subject alternative")
                    || l.contains("no name matching");
        }
        return false;
    }

    private static JsonNode synthetic(String type, String detail, boolean retryable) {
        return OliviaDbClient.JSON
                .createObjectNode()
                .put("type", type)
                .put("detail", detail)
                .put("retryable", retryable);
    }
}
