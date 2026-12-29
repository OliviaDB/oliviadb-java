// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.oliviadb.client.OliviaDbException;
import com.oliviadb.client.Snapshot;
import com.oliviadb.client.internal.CursorText;
import com.oliviadb.client.v2.Cursor;
import com.oliviadb.client.v2.KeyText;
import com.oliviadb.client.v2.Version;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

/**
 * Entities of one type, read page by page. Each option returns a new listing; iterating reads every page, at one version
 * when the profile allows it, and never stops short without an error.
 *
 * {@snippet :
 * import com.oliviadb.client.model.Listing;
 * import com.oliviadb.client.model.Page;
 * Listing<String> base = null;
 * if (base != null) {
 *     Page<String> first = base.from("A").to("Z").descending().limit(25).page();
 *     if (first.hasMore()) {
 *         Page<String> next = base.after(first.cursor()).limit(25).page();
 *         System.out.println(next.items().size());
 *     }
 *     for (String item : base.limit(50)) {
 *         System.out.println(item);
 *     }
 * }
 * }
 *
 * @param <T> the listed class
 */
public final class Listing<T> implements Iterable<T> {
    private record Options(
            String from,
            String to,
            Cursor after,
            Integer limit,
            boolean desc,
            Condition<?> where,
            String asOf,
            Snapshot snapshot) {}

    private final EntityDb db;
    private final Info info;
    private final Address<?> parent;
    private final Lookup index;
    /** The transaction that reads, or null. */
    private final Tx txn;
    /** Told the version of each page: the dependency of a transaction's listing. */
    private final java.util.function.Consumer<String> read;

    private final Options o;

    Listing(EntityDb db, Info info, Address<?> parent, Lookup index) {
        this(db, info, parent, index, null);
    }

    Listing(EntityDb db, Info info, Address<?> parent, Lookup index, Tx txn) {
        this(db, info, parent, index, txn, null, new Options(null, null, null, null, false, null, null, null));
    }

    Listing(
            EntityDb db,
            Info info,
            Address<?> parent,
            Lookup index,
            Tx txn,
            java.util.function.Consumer<String> read,
            Options o) {
        this.db = db;
        this.info = info;
        this.parent = parent;
        this.index = index;
        this.txn = txn;
        this.read = read;
        this.o = o;
    }

    Listing<T> guarded(java.util.function.Consumer<String> told) {
        return new Listing<>(db, info, parent, index, txn, told, o);
    }

    private Listing<T> with(Options n) {
        return new Listing<>(db, info, parent, index, txn, read, n);
    }

    private String bound(Object[] key) {
        if (index != null) {
            // An index listing's bounds are values of the last part.
            if (key.length != 1) {
                throw new IllegalArgumentException("from and to of an index listing take the last part's value");
            }
            return Codecs.part(key[0]);
        }
        if (key.length == 0 || key.length > info.keys.size()) {
            throw new IllegalArgumentException(
                    info.cls.getSimpleName() + ": a bound names the key or its leading parts");
        }
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < key.length; i++) {
            if (!Codecs.boxed(info.keys.get(i).type()).isInstance(key[i])) {
                throw new IllegalArgumentException(
                        info.cls.getSimpleName() + "." + info.keys.get(i).name() + ": a "
                                + info.keys.get(i).type().getSimpleName());
            }
            parts.add(Codecs.part(key[i]));
        }
        return String.join(",", parts);
    }

    /** The lower end, inclusive. */
    public Listing<T> from(Object... key) {
        return with(new Options(bound(key), o.to, o.after, o.limit, o.desc, o.where, o.asOf, o.snapshot));
    }

    /** The upper end, inclusive. */
    public Listing<T> to(Object... key) {
        return with(new Options(o.from, bound(key), o.after, o.limit, o.desc, o.where, o.asOf, o.snapshot));
    }

    /** Starts the page strictly after {@code cursor} from a previous {@link Page}. */
    public Listing<T> after(Cursor cursor) {
        return with(new Options(o.from, o.to, cursor, o.limit, o.desc, o.where, o.asOf, o.snapshot));
    }

    /** The most items of one page. */
    public Listing<T> limit(int n) {
        return with(new Options(o.from, o.to, o.after, n, o.desc, o.where, o.asOf, o.snapshot));
    }

    /** Orders the listing in descending key order; throws {@link IllegalArgumentException} on index listings. */
    public Listing<T> descending() {
        if (index != null) {
            throw new IllegalArgumentException("an index listing has no descending order");
        }
        return with(new Options(o.from, o.to, o.after, o.limit, true, o.where, o.asOf, o.snapshot));
    }

    /** Filters the listing by {@code condition} (joined with any existing filter by "and"). */
    public Listing<T> where(Condition<T> condition) {
        Condition<?> both = o.where == null ? condition : and(o.where, condition);
        return with(new Options(o.from, o.to, o.after, o.limit, o.desc, both, o.asOf, o.snapshot));
    }

    @SuppressWarnings("unchecked")
    private static <X> Condition<?> and(Condition<X> a, Condition<?> b) {
        return a.and((Condition<X>) b);
    }

    /** Pins the listing to snapshot {@code version}; throws {@link IllegalStateException} inside a transaction. */
    public Listing<T> asOf(Version version) {
        if (txn != null) {
            throw new IllegalStateException("a transaction's listing takes no asOf");
        }
        return with(new Options(o.from, o.to, o.after, o.limit, o.desc, o.where, version.toString(), o.snapshot));
    }

    /** Controls snapshot consistency across pages ({@link Snapshot#REQUIRED} or {@link Snapshot#ANY}); throws {@link IllegalStateException} inside a transaction. */
    public Listing<T> snapshot(Snapshot snapshot) {
        if (txn != null) {
            throw new IllegalStateException("a transaction's listing takes no snapshot");
        }
        Objects.requireNonNull(snapshot);
        return with(new Options(o.from, o.to, o.after, o.limit, o.desc, o.where, o.asOf, snapshot));
    }

    /** Executes the listing query and returns one {@link Page} of matching entities. */
    public Page<T> page() {
        if (txn != null) {
            txn.mayRead();
        }
        Map<String, String> q = new LinkedHashMap<>();
        String pinned = o.asOf;
        boolean oneState = true;
        if (o.after != null) {
            String[] c = CursorText.read(identity(), o.after.text())
                    .orElseThrow(
                            () -> new InvalidCursorException(
                                    "this text is not a cursor of this listing (the same node, index, bounds, order and condition)"));
            if (pinned == null && !c[0].isEmpty()) {
                pinned = c[0];
            }
            oneState = pinned != null;
            put(q, "after", c[1]);
        }
        put(q, "from", o.from);
        put(q, "to", o.to);
        put(q, "limit", o.limit == null ? null : o.limit.toString());
        put(q, "order", o.desc ? "desc" : null);
        put(q, "where", where());
        put(q, "as_of", pinned);
        JsonNode answer;
        try {
            answer = ask(q);
        } catch (OliviaDbException.ForbiddenException e) {
            if (pinned == null || o.asOf != null || o.snapshot == Snapshot.REQUIRED) {
                throw e;
            }
            // The profile does not allow as_of: the pages are read as the data are then.
            q.remove("as_of");
            pinned = "";
            oneState = false;
            answer = ask(q);
        }
        String version = answer.path("version").asText("");
        if (read != null) {
            read.accept(version);
        }
        List<Object> items = index == null ? nodes(answer, version) : hits(answer, version);
        if (info.root != null) {
            items = items.stream().filter(x -> x.getClass() == info.cls).toList();
        }
        JsonNode next = answer.get("next");
        String state = pinned == null ? version : pinned;
        Cursor cursor = next == null || next.isNull() ? null : cursorAt(state, next.asText());
        @SuppressWarnings("unchecked")
        List<T> typed = (List<T>) (List<?>) List.copyOf(items);
        return new Page<>(typed, cursor, oneState, version.isEmpty() ? null : Version.parse(version));
    }

    /** What a cursor is bound to: the parent, the node, the index and its values, the bounds, order and condition. */
    private List<String> identity() {
        return java.util.Arrays.asList(
                parent == null ? info.name : parent.path + "/" + info.name,
                index == null ? null : String.join(",", index.by()),
                index == null
                        ? null
                        : String.join(
                                ",",
                                index.key().stream().map(KeyText::encodePart).toList()),
                o.from,
                o.to,
                o.desc ? "desc" : "asc",
                where());
    }

    /** The cursor of this listing behind {@code next}, of the state {@code state} (empty: none). */
    Cursor cursorAt(String state, String next) {
        return new Cursor(CursorText.write(identity(), state, next));
    }

    /** The caller's condition and, of a case's listing, the one on the discriminator (1.5). */
    private String where() {
        JsonNode asked = o.where == null ? null : o.where.wire();
        if (info.root == null || info.members.isEmpty() || index != null) {
            return asked == null ? null : asked.toString();
        }
        var json = com.fasterxml.jackson.databind.node.JsonNodeFactory.instance;
        List<ObjectNode> any = info.members.stream()
                .map(m -> {
                    ObjectNode one = json.objectNode();
                    one.putObject(info.disc).put("eq", m);
                    return one;
                })
                .toList();
        ObjectNode cases = any.get(0);
        if (any.size() > 1) {
            cases = json.objectNode();
            cases.putArray("or").addAll(any);
        }
        if (asked == null) {
            return cases.toString();
        }
        ObjectNode both = json.objectNode();
        both.putArray("and").add(asked).add(cases);
        return both.toString();
    }

    private String named(List<String> by) {
        // The index on exactly these fields, else one that starts with them.
        for (boolean exact : new boolean[] {true, false}) {
            for (var i : info.indexes) {
                var fields = java.util.Arrays.stream(i.fields())
                        .map(f -> f.split(" ")[0])
                        .toList();
                if (exact
                        ? fields.equals(by)
                        : fields.size() > by.size()
                                && fields.subList(0, by.size()).equals(by)) {
                    return i.name();
                }
            }
        }
        throw new IllegalArgumentException("no index of " + info.cls.getSimpleName() + " is on " + by);
    }

    private JsonNode ask(Map<String, String> q) {
        if (index != null) {
            if (index.key().size() == index.by().size()) {
                return db.link.find(info.path, index.by(), index.key(), q);
            }
            // A read by the fields takes a value for each of them: with fewer, the index is named.
            Map<String, String> p = new LinkedHashMap<>(q);
            if (!index.key().isEmpty()) {
                p.put(
                        "key",
                        String.join(
                                ",",
                                index.key().stream().map(KeyText::encodePart).toList()));
            }
            return db.link.lookup(named(index.by()), p);
        }
        return db.link.list(parent == null ? info.name : parent.path + "/" + info.name, q);
    }

    private List<Object> nodes(JsonNode answer, String version) {
        List<Object> items = new ArrayList<>();
        for (JsonNode n : answer.path("nodes")) {
            items.add(db.build(info, db.childAddress(info, parent, n), n, version, txn));
        }
        return items;
    }

    private List<Object> hits(JsonNode answer, String version) {
        List<Object> items = new ArrayList<>();
        List<Address<?>> below = new ArrayList<>();
        for (JsonNode h : answer.path("results")) {
            if (info.parent == null) {
                JsonNode root = h.path("root");
                items.add(db.build(info, db.childAddress(info, null, root), root, version, txn));
            } else {
                Address<?> a = db.addressOf(h.path("path").asText());
                if (a == null) {
                    throw new com.oliviadb.client.dsl.DecodeException(
                            "a hit outside this model: " + h.path("path").asText());
                }
                below.add(a.info == info.node() ? a : new Address<>(db, info, a.keys, a.parent, a.twin));
            }
        }
        if (!below.isEmpty()) {
            items.addAll(txn == null ? db.getAll(below) : txn.unguarded(below));
        }
        return items;
    }

    private static void put(Map<String, String> q, String name, String value) {
        if (value != null && !value.isEmpty()) {
            q.put(name, value);
        }
    }

    @Override
    public Iterator<T> iterator() {
        return new Iterator<>() {
            private Listing<T> at = Listing.this;
            private Iterator<T> items = List.<T>of().iterator();
            private boolean last;

            @Override
            public boolean hasNext() {
                while (!items.hasNext() && !last) {
                    Page<T> p = at.page();
                    items = p.items().iterator();
                    last = !p.hasMore();
                    if (!last) {
                        at = at.after(p.cursor());
                    }
                }
                return items.hasNext();
            }

            @Override
            public T next() {
                if (!hasNext()) {
                    throw new NoSuchElementException();
                }
                return items.next();
            }
        };
    }

    /** Lazily streams every matching entity across all pages; close the stream when stopping early. */
    public Stream<T> stream() {
        return StreamSupport.stream(spliterator(), false);
    }
}
