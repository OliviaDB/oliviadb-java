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
 *   <li>{@link AuthenticationException} (401): the credential does not authenticate.</li>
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
 * {@snippet :
 * import com.oliviadb.client.OliviaDbClient;
 * import com.oliviadb.client.OliviaDbException;
 * import java.net.URI;
 * import java.util.List;
 * try (OliviaDbClient client = OliviaDbClient.builder(URI.create("https://localhost:8443"))
 *         .apiKey("dev-key")
 *         .build()) {
 *     client.stateGet(List.of("demo"), "k1");
 * } catch (OliviaDbException.NotFoundException e) {
 *     System.out.println("missing: " + e.status());
 * } catch (OliviaDbException.ConflictException e) {
 *     System.out.println("conflict: " + e.index());
 * } catch (OliviaDbException.OutcomeUnknownException e) {
 *     System.out.println("unknown outcome: " + e.txnId());
 * }
 * }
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

    /** Creates an exception from HTTP {@code status} and RFC 9457 {@code problem} JSON. */
    public OliviaDbException(int status, JsonNode problem) {
        this(status, problem, null);
    }

    /** Creates an exception from HTTP {@code status}, RFC 9457 {@code problem} JSON, and optional {@code cause}. */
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
        String type = problem.path("type").asText("");
        if ("outcome-unknown".equals(type) || type.endsWith("/outcome-unknown") || status == 504) {
            return new OutcomeUnknownException(status, problem, null);
        }
        String kind = type.substring(type.lastIndexOf('/') + 1);
        String reason = problem.path("reason").asText("");
        return switch (status) {
            case 404 -> new NotFoundException(status, problem);
            case 409 -> {
                if ("idempotency-conflict".equals(kind)) {
                    yield new IdempotencyConflictException(status, problem);
                }
                yield switch (reason) {
                    case "exists" -> new DuplicateKeyException(status, problem);
                    case "unique-index" -> new UniqueViolationException(status, problem);
                    case "referenced" -> new ReferencedException(status, problem);
                    default -> new ConflictException(status, problem);
                };
            }
            case 412 -> {
                if ("condition-failed".equals(kind)) {
                    yield new ConditionFailedException(status, problem);
                }
                if ("not-yet-visible".equals(kind)) {
                    yield new NotYetVisibleException(status, problem);
                }
                yield "changed".equals(reason)
                        ? new StaleRecordException(status, problem)
                        : new PreconditionFailedException(status, problem);
            }
            case 401 -> new AuthenticationException(status, problem);
            case 403 -> new ForbiddenException(status, problem);
            case 410 ->
                "position-expired".equals(reason)
                        ? new PositionExpiredException(status, problem)
                        : new GoneException(status, problem);
            case 413 -> new TooLargeException(status, problem);
            case 429 -> new RateLimitedException(status, problem);
            case 400, 422 -> new InvalidRequestException(status, problem);
            case 503 -> new UnavailableException(status, problem, null, true);
            default -> new OliviaDbException(status, problem);
        };
    }

    /** Returns the HTTP status code (or {@code 0} for transport/client errors). */
    public int status() {
        return status;
    }

    /** Returns the RFC 9457 problem {@code type} URI or identifier. */
    public String type() {
        return type;
    }

    /** Returns the human-readable RFC 9457 problem {@code detail} text. */
    public String detail() {
        return detail;
    }

    /** Returns {@code true} when the server marked this failure safe to retry. */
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

    /** The node the problem is about (a missing node, a node that exists, the node a condition or version guard refused). */
    public Optional<String> path() {
        return text("path");
    }

    /** The name the caller gave the condition that failed ({@link ConditionFailedException}). */
    public Optional<String> conditionName() {
        return text("condition_name");
    }

    /** {@code where} or {@code after}: which condition list of the operation failed. */
    public Optional<String> phase() {
        return text("phase");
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

        /**
         * Every {@code exists} and {@code unique-index} conflict of the refused transaction, in the order of its
         * operations, at most 32; empty when the server does not send them (capability {@code errors.conflicts}).
         * The problem's own {@link #index()} and {@link #existing()} are those of the first.
         *
         * @return the conflicts
         */
        public java.util.List<Conflict> conflicts() {
            java.util.List<Conflict> out = new java.util.ArrayList<>();
            for (JsonNode c : problem().path("conflicts")) {
                out.add(new Conflict(
                        c.path("op_index").asInt(),
                        c.path("reason").asText(),
                        c.path("path").asText(),
                        c.path("existing").asText(),
                        c.hasNonNull("index")
                                ? java.util.Optional.of(c.get("index").asText())
                                : java.util.Optional.empty()));
            }
            return out;
        }

        /**
         * On a version conflict of a state write: the revision the write named.
         *
         * @return the revision, empty for another conflict
         */
        public OptionalLong expectedRevision() {
            return revision("expected_revision");
        }

        /**
         * On a version conflict of a state write: the revision the document has.
         *
         * @return the revision, empty for another conflict
         */
        public OptionalLong actualRevision() {
            return revision("actual_revision");
        }

        // The server writes it as a decimal string, like every 64-bit member of a problem.
        private OptionalLong revision(String member) {
            String v = problem().path(member).asText("");
            return v.matches("[0-9]{1,18}") ? OptionalLong.of(Long.parseLong(v)) : OptionalLong.empty();
        }
    }

    /**
     * One conflict of a refused transaction (spec {@code native-protocol.md} 4.11).
     *
     * @param opIndex the place of the operation in the transaction
     * @param reason {@code exists} or {@code unique-index}
     * @param path the node the operation writes
     * @param existing the node that holds the key
     * @param index the unique index, for {@code unique-index}
     */
    public record Conflict(
            int opIndex, String reason, String path, String existing, java.util.Optional<String> index) {}

    /** 409 {@code exists}: the node to insert is already there ({@link #existing()}). */
    public static class DuplicateKeyException extends ConflictException {
        DuplicateKeyException(int status, JsonNode problem) {
            super(status, problem);
        }
    }

    /** 409 {@code unique-index}: another node holds the key of a unique index ({@link #index()}, {@link #existing()}). */
    public static class UniqueViolationException extends ConflictException {
        UniqueViolationException(int status, JsonNode problem) {
            super(status, problem);
        }
    }

    /** 409 {@code referenced}: a {@code restrict} rule keeps the node ({@link #target()}, {@link #field()}). */
    public static class ReferencedException extends ConflictException {
        ReferencedException(int status, JsonNode problem) {
            super(status, problem);
        }
    }

    /** 409 {@code idempotency-conflict}: the idempotency key was used for another request. */
    public static class IdempotencyConflictException extends ConflictException {
        IdempotencyConflictException(int status, JsonNode problem) {
            super(status, problem);
        }
    }

    /** 412 {@code condition-failed}: a {@code where} or {@code after} condition did not hold ({@link #conditionName()}, {@link #phase()}, {@link #path()}). */
    public static class ConditionFailedException extends PreconditionFailedException {
        private transient JsonNode failedCondition;

        ConditionFailedException(int status, JsonNode problem) {
            super(status, problem);
        }

        /**
         * The condition of the type {@code type} that was refused: one the schema declares, asked for with
         * {@code Guards.require}. Empty for an ad-hoc condition, a condition of another node type, and a name
         * this code does not know.
         *
         * @param type a generated condition enum ({@code Account.Condition.class})
         * @param <C> the enum
         * @return the constant
         */
        public <C extends Enum<C> & DeclaredCondition> java.util.Optional<C> condition(Class<C> type) {
            if (!problem().path("declared").asBoolean() || path().isEmpty()) {
                return java.util.Optional.empty();
            }
            String[] levels = path().get().split("/");
            StringBuilder node = new StringBuilder(levels[0]);
            for (int i = 2; i < levels.length; i += 2) {
                node.append('/').append(levels[i]);
            }
            String name = conditionName().orElse("");
            return java.util.Arrays.stream(type.getEnumConstants())
                    .filter(c -> c.nodeType().contentEquals(node)
                            && c.conditionName().equals(name))
                    .findFirst();
        }

        /**
         * Keeps the condition of the request that did not hold, as sent (the version 2 handle does).
         *
         * @param sent the condition on the wire
         */
        public void failedCondition(JsonNode sent) {
            this.failedCondition = sent;
        }

        /**
         * Whether {@code c} is the condition of the version 2 write that did not hold: matched by what it says, so
         * the application keeps a condition as a value and writes no name (OliviaDB/oliviadb#321).
         *
         * @param c a condition
         * @return whether it is the one that failed
         */
        public boolean failed(com.oliviadb.client.v2.Condition c) {
            return failedCondition != null && failedCondition.equals(c.wire());
        }
    }

    /** 412 {@code changed}: the node changed since the version the request guarded ({@link #path()}). */
    public static class StaleRecordException extends PreconditionFailedException {
        protected StaleRecordException(int status, JsonNode problem) {
            super(status, problem);
        }
    }

    /** 412 {@code not-yet-visible}: a version or time that this transaction cannot read yet. */
    public static class NotYetVisibleException extends PreconditionFailedException {
        NotYetVisibleException(int status, JsonNode problem) {
            super(status, problem);
        }
    }

    /** 410: the version asked for is older than the versions kept. */
    public static class GoneException extends OliviaDbException {
        GoneException(int status, JsonNode problem) {
            super(status, problem);
        }
    }

    /**
     * 410 {@code position-expired}: the changes after a stream's position are no longer kept (spec
     * {@code sdk-dsl.md} 8). Read the data again and open a new stream; it is never retried.
     */
    public static class PositionExpiredException extends GoneException {
        PositionExpiredException(int status, JsonNode problem) {
            super(status, problem);
        }

        /** The position that was refused. */
        public java.util.Optional<String> position() {
            return member("position");
        }

        /** The oldest position the server accepts; empty from a server older than 0.7. */
        public java.util.Optional<String> oldestPosition() {
            return member("oldest_position");
        }

        private java.util.Optional<String> member(String name) {
            return java.util.Optional.ofNullable(problem().path(name).asText(null));
        }
    }

    /** 413: the request is over a limit of the server ({@link #limit()}); split it. */
    public static class TooLargeException extends OliviaDbException {
        TooLargeException(int status, JsonNode problem) {
            super(status, problem);
        }
    }

    /** 429: too many requests; the request was not applied, wait and send it again. */
    public static class RateLimitedException extends OliviaDbException {
        RateLimitedException(int status, JsonNode problem) {
            super(status, problem);
        }
    }

    /** 412: a precondition of the request did not hold. */
    public static class PreconditionFailedException extends OliviaDbException {
        protected PreconditionFailedException(int status, JsonNode problem) {
            super(status, problem);
        }
    }

    /** 401: the credential does not authenticate. Sending it again fails again. */
    public static class AuthenticationException extends OliviaDbException {
        AuthenticationException(int status, JsonNode problem) {
            super(status, problem);
        }
    }

    /** 403: no grant covers the request. */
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

    /** The server is older than the call needs; nothing was written. */
    public static class NotSupportedException extends InvalidRequestException {
        /** Creates an unsupported-feature exception from {@code status} and RFC 9457 {@code problem}. */
        public NotSupportedException(int status, JsonNode problem) {
            super(status, problem);
        }
    }

    /**
     * The write may or may not have been applied (504, or a timeout or lost connection after the
     * request was sent). Do not send it again blindly: read the data to find out, or use a request
     * that carries its own idempotency (a check, an {@code expected_version}, a unique key).
     */
    public static class OutcomeUnknownException extends OliviaDbException {
        protected OutcomeUnknownException(int status, JsonNode problem, Throwable cause) {
            super(status, problem, cause);
        }

        /**
         * The write's transaction handle (capability {@code txn.id}): {@code outcome(txnId)} says what became
         * of it.
         */
        public java.util.Optional<String> txnId() {
            return java.util.Optional.ofNullable(problem().path("txn_id").textValue());
        }

        /** The version the write is in, when the server said (it committed on one node). */
        public OptionalLong version() {
            JsonNode n = problem().path("version");
            return n.canConvertToLong() ? OptionalLong.of(n.asLong()) : OptionalLong.empty();
        }
    }

    /**
     * This client or connection is closed: no later request on it can succeed, so {@link
     * #retryable()} is false. The request was not done. Connect again, or use {@link NativePool},
     * which does that itself.
     */
    public static class ConnectionClosedException extends UnavailableException {
        ConnectionClosedException(int status, JsonNode problem, Throwable cause) {
            super(status, problem, cause);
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
            if (isTlsMismatch(c)) {
                return new UnavailableException(
                        503,
                        synthetic(
                                "unavailable",
                                detail + " (the request did not reach the server: TLS on one side of the"
                                        + " connection only)",
                                false),
                        cause);
            }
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

    /** A failure of the connection that trying again cannot mend: a certificate, or TLS on one side only. */
    static boolean isFinalFailure(Throwable cause) {
        for (Throwable c = cause; c != null; c = c.getCause()) {
            if (isTlsMismatch(c) || isCertificateFailure(c)) {
                return true;
            }
            if (c.getCause() == c) {
                break;
            }
        }
        return false;
    }

    private static boolean isTlsMismatch(Throwable c) {
        if (!(c instanceof javax.net.ssl.SSLException) || c.getMessage() == null) {
            return false;
        }
        String l = c.getMessage().toLowerCase(java.util.Locale.ROOT);
        return l.contains("unrecognized ssl message") || l.contains("plaintext") || l.contains("tls alert");
    }

    /**
     * 503 for a connection or client that is closed for good: retrying on this same instance can
     * never succeed ({@code retryable} is {@code false}; OliviaDB/oliviadb#957).
     */
    static OliviaDbException unavailableClosed(String detail, Throwable cause) {
        return new ConnectionClosedException(503, synthetic("unavailable", detail, false), cause);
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
