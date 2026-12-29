// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.v2;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.oliviadb.client.OliviaDbException;
import com.oliviadb.client.Snapshot;
import com.oliviadb.client.internal.CursorText;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * One listing a profile grants, made by the generated {@code list...} method (spec {@code sdk-dsl.md} 3.2,
 * OliviaDB/oliviadb#353): the options are methods that each return a new listing; {@code V2Db.list} reads a page,
 * {@code V2Db.all} every item.
 *
 * {@snippet :
 * import com.oliviadb.client.dsl.V2Db;
 * import com.oliviadb.client.v2.Cursor;
 * import com.oliviadb.client.v2.Listing;
 * import com.oliviadb.client.v2.NoCond;
 * import com.oliviadb.client.v2.Page;
 * import com.oliviadb.client.v2.Version;
 * V2Db db = null;
 * Listing<String, String, NoCond> base = null;
 * if (db != null && base != null) {
 *     Page<String> p = db.list(base.from("A").to("Z").descending().limit(25).asOf(Version.parse("7")));
 *     if (p.hasMore()) {
 *         db.list(base.after(new Cursor(p.cursor().text())).limit(25));
 *     }
 * }
 * }
 *
 * @param <T> what a page holds
 * @param <B> what {@code from} and {@code to} take
 * @param <C> the condition {@code where} takes
 */
public final class Listing<T, B, C extends Cond> {
    private static final ObjectMapper JSON = new ObjectMapper();

    /** How the handle reads: a page of a listing and a page of an index range. */
    public interface Reader {
        /** The answer of a listing: {@code nodes}, {@code next}, {@code version}. */
        JsonNode list(String path, Map<String, String> params);

        /** A count or aggregate of a listing: a JSON answer on both transports. */
        default JsonNode total(String path, Map<String, String> params) {
            throw new WireException("this reader has no totals");
        }

        /** A page of an index range: each hit with its record's root (null where not shown). */
        Hits lookup(String index, Map<String, String> params);
    }

    /**
     * A page of an index range.
     *
     * @param hits the hits
     * @param next the next cursor of the server; null at the end
     * @param version the version read
     */
    public record Hits(List<Find.Hit<JsonNode>> hits, String next, long version) {}

    private record Options(
            String from,
            String to,
            Cursor after,
            Integer limit,
            boolean desc,
            String where,
            String asOf,
            Snapshot snapshot) {
        static final Options NONE = new Options(null, null, null, null, false, null, null, null);
    }

    private final String path;
    private final String index;
    private final String indexKey;
    private final Function<JsonNode, T> node;
    private final Function<Find.Hit<JsonNode>, T> hit;
    private final Function<B, String> bound;
    private final boolean stateAllowed;
    /** The most nodes one request may examine: the grant's {@code limit}. */
    private final int grantLimit;

    private final Options o;

    private Listing(
            String path,
            String index,
            String indexKey,
            Function<JsonNode, T> node,
            Function<Find.Hit<JsonNode>, T> hit,
            Function<B, String> bound,
            boolean stateAllowed,
            int grantLimit,
            Options o) {
        this.path = path;
        this.index = index;
        this.indexKey = indexKey;
        this.node = node;
        this.hit = hit;
        this.bound = bound;
        this.stateAllowed = stateAllowed;
        this.grantLimit = grantLimit;
        this.o = o;
    }

    /** Used by generated code: the nodes under a collection path. */
    public static <T, B, C extends Cond> Listing<T, B, C> nodes(
            String path, Function<JsonNode, T> read, Function<B, String> bound, boolean stateAllowed) {
        return new Listing<>(path, null, "", read, null, bound, stateAllowed, 1000, Options.NONE);
    }

    /** Used by generated code: the entries of an index, {@code key} its leading parts. */
    public static <R, B, C extends Cond> Listing<Find.Hit<R>, B, C> hits(
            String index,
            List<String> key,
            Function<JsonNode, R> read,
            Function<B, String> bound,
            boolean stateAllowed) {
        Function<Find.Hit<JsonNode>, Find.Hit<R>> f =
                h -> new Find.Hit<>(h.path(), h.record(), h.root() == null ? null : read.apply(h.root()));
        return new Listing<>("", index, String.join(",", key), null, f, bound, stateAllowed, 1000, Options.NONE);
    }

    /** Used by generated code: the grant's {@code limit}. */
    public Listing<T, B, C> grantLimit(int n) {
        return new Listing<>(path, index, indexKey, node, hit, bound, stateAllowed, n, o);
    }

    private Listing<T, B, C> with(Options next) {
        return new Listing<>(path, index, indexKey, node, hit, bound, stateAllowed, grantLimit, next);
    }

    private String text(B b) {
        if (bound == null || b == null) {
            throw new WireException("the listing " + path + " takes no such bound");
        }
        return bound.apply(b);
    }

    /** Starts at these leading key parts (inclusive): the lower end, in either order. */
    public Listing<T, B, C> from(B first) {
        return with(new Options(text(first), o.to, o.after, o.limit, o.desc, o.where, o.asOf, o.snapshot));
    }

    /** Ends at these leading key parts (inclusive). */
    public Listing<T, B, C> to(B last) {
        return with(new Options(o.from, text(last), o.after, o.limit, o.desc, o.where, o.asOf, o.snapshot));
    }

    /** Goes on behind a page's cursor. */
    public Listing<T, B, C> after(Cursor cursor) {
        return with(new Options(o.from, o.to, cursor, o.limit, o.desc, o.where, o.asOf, o.snapshot));
    }

    /** The most items of one page. */
    public Listing<T, B, C> limit(int n) {
        return with(new Options(o.from, o.to, o.after, n, o.desc, o.where, o.asOf, o.snapshot));
    }

    /** Reverse key order (not of an index listing). */
    public Listing<T, B, C> descending() {
        if (index != null) {
            throw new WireException("an index listing has no descending order");
        }
        return with(new Options(o.from, o.to, o.after, o.limit, true, o.where, o.asOf, o.snapshot));
    }

    /** Only the items the condition holds for. */
    public Listing<T, B, C> where(C condition) {
        return with(new Options(
                o.from, o.to, o.after, o.limit, o.desc, condition.toCond().toString(), o.asOf, o.snapshot));
    }

    /** The state at a version (the profile must say {@code as_of allowed}). */
    public Listing<T, B, C> asOf(Version version) {
        return with(new Options(o.from, o.to, o.after, o.limit, o.desc, o.where, version.toString(), o.snapshot));
    }

    /** The newest state at or before a moment. */
    public Listing<T, B, C> asOf(Instant at) {
        return with(new Options(o.from, o.to, o.after, o.limit, o.desc, o.where, at.toString(), o.snapshot));
    }

    /**
     * Every page from one state, or the server's refusal (the profile does not say {@code as_of allowed}). Without it
     * such a profile is read over the data as they change.
     */
    public Listing<T, B, C> snapshot(Snapshot snapshot) {
        java.util.Objects.requireNonNull(snapshot, "snapshot");
        return with(new Options(o.from, o.to, o.after, o.limit, o.desc, o.where, o.asOf, snapshot));
    }

    /** The listing behind the last node a tree holds ({@link Tree#rest}). */
    boolean stateAllowed() {
        return stateAllowed;
    }

    boolean required() {
        return o.snapshot == Snapshot.REQUIRED;
    }

    java.util.Optional<Listing<T, B, C>> rest(Map<String, String> cuts, Version version) {
        String after = index == null ? cuts.get(path) : null;
        if (after == null) {
            return java.util.Optional.empty();
        }
        return java.util.Optional.of(
                after(new Cursor(CursorText.write(identity(), stateAllowed ? version.toString() : "", after))));
    }

    /** One page, read through {@code reader}; {@code V2Db.list} calls it. */
    public Page<T> read(Reader reader) {
        String id = index == null ? path : "index:" + index + ":" + indexKey;
        String order = o.desc ? "desc" : "asc";
        String pinned = o.asOf;
        boolean oneState = true;
        var q = new LinkedHashMap<String, String>();
        put(q, "from", o.from);
        put(q, "to", o.to);
        if (o.after != null) {
            String[] c = CursorText.read(identity(), o.after.text()).orElse(null);
            if (c == null) {
                String[] older = olderParts(o.after);
                if (!older[0].equals(id) || !older[1].equals(order)) {
                    throw new InvalidCursorException("the cursor is of another listing or order (" + older[0] + " "
                            + older[1] + "), not of " + id + " " + order);
                }
                c = new String[] {older[2], older[3]};
            }
            if (pinned == null && !c[0].isEmpty()) {
                pinned = c[0];
            }
            if (pinned == null && o.snapshot == Snapshot.REQUIRED) {
                throw new InvalidCursorException("the cursor carries no state: it is of a listing read without one");
            }
            oneState = pinned != null;
            q.put("after", c[1]);
        }
        put(q, "limit", o.limit == null ? null : o.limit.toString());
        put(q, "order", o.desc ? "desc" : null);
        put(q, "where", o.where);
        put(q, "as_of", pinned);
        var items = new ArrayList<T>();
        String next;
        Version version;
        if (index == null) {
            JsonNode v = reader.list(path, q);
            JsonNode nodes = v.get("nodes");
            if (nodes == null || !nodes.isArray()) {
                throw new WireException("a listing without nodes");
            }
            nodes.forEach(n -> items.add(node.apply(n)));
            next = v.hasNonNull("next") ? v.get("next").textValue() : null;
            version = Version.fromJson(v.get("version"));
        } else {
            if (!indexKey.isEmpty()) {
                q.put("key", indexKey);
            }
            Hits page = reader.lookup(index, q);
            page.hits().forEach(h -> items.add(hit.apply(h)));
            next = page.next();
            version = Version.parse(Long.toUnsignedString(page.version()));
        }
        if (pinned == null && (stateAllowed || o.snapshot == Snapshot.REQUIRED)) {
            pinned = version.toString();
        }
        Cursor cursor =
                next == null ? null : new Cursor(CursorText.write(identity(), pinned == null ? "" : pinned, next));
        return new Page<>(List.copyOf(items), cursor, oneState, version, this);
    }

    /** The answers of an aggregate over the whole listing, a request per page, in one state. */
    private void answers(Reader reader, Map<String, String> extra, Consumer<JsonNode> each) {
        if (index != null) {
            throw new WireException("the listing of an index has no totals: the server has no aggregate over an index");
        }
        String given = o.limit != null ? "limit" : o.after != null ? "after" : o.desc ? "descending" : null;
        if (given != null) {
            throw new WireException("a total is of the whole listing: it takes no " + given);
        }
        String pinned = o.asOf;
        boolean pin = true;
        String after = null;
        while (true) {
            var q = new LinkedHashMap<String, String>();
            q.put("limit", Integer.toString(Math.min(grantLimit, 1000)));
            q.putAll(extra);
            put(q, "from", o.from);
            put(q, "to", o.to);
            put(q, "where", o.where);
            put(q, "after", after);
            put(q, "as_of", pinned);
            JsonNode v;
            try {
                v = reader.total(path, q);
            } catch (OliviaDbException e) {
                if (o.snapshot == Snapshot.ANY && pin && o.asOf == null && pinned != null && e.refusesAsOf()) {
                    pinned = null;
                    pin = false;
                    continue;
                }
                throw e;
            }
            each.accept(v);
            if (pinned == null && pin) {
                pinned = Version.fromJson(v.get("version")).toString();
            }
            if (!v.hasNonNull("next")) {
                return;
            }
            String next = v.get("next").textValue();
            if (next.equals(after)) {
                throw new WireException(
                        "the total's next did not advance: stopped instead of reading the same page again");
            }
            after = next;
        }
    }

    private static long number(JsonNode v, String what) {
        if (v != null && v.canConvertToLong()) {
            return v.longValue();
        }
        if (v != null && v.isTextual()) {
            return Long.parseLong(v.textValue());
        }
        throw new WireException(what + ": " + v + " is not a count");
    }

    private static JsonNode aggregate(JsonNode v, String op, String name) {
        JsonNode a = v.get("aggregate");
        if (a == null || !a.isObject()) {
            throw new WireException(op + " of " + name + ": no aggregate in the answer");
        }
        return a;
    }

    /** How many items the listing has; {@code V2Db.count} calls it. */
    public long count(Reader reader) {
        long[] n = {0};
        answers(reader, Map.of(), v -> n[0] += number(v.get("count"), "count"));
        return n[0];
    }

    private <S extends Number> Added<S> added(Reader reader, SumField<?, ?, S> f) {
        var out = new Added<S>();
        answers(reader, Map.of("aggregate", "sum:" + f.name()), v -> {
            JsonNode a = aggregate(v, "sum", f.name());
            if (a.hasNonNull("value")) {
                out.total = f.add(out.total, f.total(a.get("value")));
                out.values += number(a.get("values"), "values");
            }
        });
        return out;
    }

    private static final class Added<S> {
        S total;
        long values;
    }

    /** The exact sum of a field; {@code V2Db.sum} calls it. */
    public <S extends Number> Optional<S> sum(Reader reader, SumField<?, ?, S> f) {
        return Optional.ofNullable(added(reader, f).total);
    }

    /** The sum divided by the number of values; {@code V2Db.avg} calls it. */
    public <S extends Number> Optional<BigDecimal> avg(
            Reader reader, SumField<?, ?, S> f, int scale, RoundingMode mode) {
        if (scale < 0 || scale > Decimals.MAX_DIGITS) {
            throw new WireException("avg: scale " + scale + " must be from 0 to " + Decimals.MAX_DIGITS);
        }
        Added<S> a = added(reader, f);
        if (a.total == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(f.asDecimal(a.total).divide(BigDecimal.valueOf(a.values), scale, mode));
        } catch (ArithmeticException e) {
            throw new WireException("avg: " + a.total + " / " + a.values + " does not end at " + scale + " places");
        }
    }

    /** The least ({@code op} {@code min}) or greatest value of a field; {@code V2Db} calls it. */
    public <V> Optional<V> extreme(Reader reader, String op, OrderField<?, V> f) {
        List<V> best = new ArrayList<>(1);
        int want = "min".equals(op) ? -1 : 1;
        answers(reader, Map.of("aggregate", op + ":" + f.name()), v -> {
            JsonNode a = aggregate(v, op, f.name());
            if (a.hasNonNull("value")) {
                V x = f.codec().decode(a.get("value"));
                if (best.isEmpty()) {
                    best.add(x);
                } else if (Integer.signum(compare(x, best.get(0))) == want) {
                    best.set(0, x);
                }
            }
        });
        return best.stream().findFirst();
    }

    /** The server orders strings by their UTF-8 bytes, which is the order of their code points. */
    @SuppressWarnings("unchecked")
    private static <V> int compare(V a, V b) {
        if (a instanceof String x && b instanceof String y) {
            return Arrays.compare(x.codePoints().toArray(), y.codePoints().toArray());
        }
        return ((Comparable<V>) a).compareTo(b);
    }

    /** One group per distinct value of the keys; {@code V2Db.groupBy} calls it. */
    public <R, S extends Number> List<Group<R, S>> groups(
            Reader reader, List<? extends GroupField<R, ?>> keys, SumField<R, ?, S> sum) {
        List<String> names = keys.stream().map(k -> k.name()).toList();
        if (names.isEmpty() || names.size() > 4 || names.stream().distinct().count() != names.size()) {
            throw new WireException("groupBy takes one to four different keys, not " + names);
        }
        var params = new LinkedHashMap<String, String>();
        params.put("group_by", String.join(",", names));
        if (sum != null) {
            params.put("aggregate", "sum:" + sum.name());
        }
        var merged = new LinkedHashMap<List<JsonNode>, Group<R, S>>();
        answers(reader, params, v -> {
            JsonNode groups = v.get("groups");
            if (groups == null || !groups.isArray()) {
                throw new WireException("groupBy: no groups in the answer");
            }
            for (JsonNode g : groups) {
                JsonNode key = g.get("key");
                List<JsonNode> at = names.stream().map(n -> key.get(n)).toList();
                S more = null;
                if (sum != null && g.path("aggregate").hasNonNull("value")) {
                    more = sum.total(g.get("aggregate").get("value"));
                }
                Group<R, S> had = merged.get(at);
                long count = number(g.get("count"), "count") + (had == null ? 0 : had.count());
                S total = had == null ? null : had.sum().orElse(null);
                if (more != null) {
                    total = sum.add(total, more);
                }
                merged.put(at, new Group<>(key, count, total));
            }
        });
        return List.copyOf(merged.values());
    }

    private static void put(Map<String, String> q, String name, String value) {
        if (value != null) {
            q.put(name, value);
        }
    }

    /** What a cursor is bound to. */
    private List<String> identity() {
        return java.util.Arrays.asList(
                path, index, index == null ? null : indexKey, o.from, o.to, o.desc ? "desc" : "asc", o.where);
    }

    /** {@code [listing, order, state, next]} of a cursor of a 0.7.0 client: hex of a JSON array, no checksum. */
    private static String[] olderParts(Cursor c) {
        try {
            var bytes = HexFormat.of().parseHex(c.text());
            String[] v = JSON.readValue(new String(bytes, StandardCharsets.UTF_8), String[].class);
            if (v.length == 4) {
                return v;
            }
        } catch (IllegalArgumentException | JsonProcessingException e) {
            throw new InvalidCursorException(
                    "this text is not a cursor of this listing: it is of another listing, index, bounds, order or condition,"
                            + " or it was changed");
        }
        throw new InvalidCursorException(
                "this text is not a cursor of this listing: it is of another listing, index, bounds, order or condition,"
                        + " or it was changed");
    }
}
