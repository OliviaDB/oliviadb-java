// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data;

import com.oliviadb.data.ProgramCatalog.PcbSpec;
import com.oliviadb.data.ProgramCatalog.Senfld;
import com.oliviadb.data.ProgramCatalog.Senseg;
import com.oliviadb.data.layout.SegmentLayout;
import com.oliviadb.data.layout.WriterLayoutHook;
import com.oliviadb.data.mapping.OliviaDbMappingContext;
import com.oliviadb.data.mapping.OliviaDbPersistentEntity;
import com.oliviadb.data.mapping.OliviaDbPersistentProperty;
import com.oliviadb.dli.DliException;
import com.oliviadb.dli.DliProgram;
import com.oliviadb.dli.DliStatus;
import com.oliviadb.dli.SsaList;
import com.oliviadb.spring.DliTemplate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.Spliterator;
import java.util.Spliterators;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.springframework.dao.InvalidDataAccessApiUsageException;
import org.springframework.data.mapping.MappingException;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Aggregates over DL/I: a root segment type with its {@code @Child} collections, read and
 * written with the calls of the program the mapping generates ({@link ProgramCatalog}).
 *
 * <p>Units of work: inside a transaction of {@code OliviaDbTransactionManager} the transaction's
 * program is used ({@code <prefix>G}, PROCOPT=G, for a read-only transaction; else
 * {@code <prefix>A}); outside one each call is a unit of work of its own (a {@code Stream}
 * keeps its program until it is closed or read to the end). Reads at a version
 * ({@link #asOf}) use a read-only program scheduled at that version.
 *
 * <p>Saving an aggregate writes what changed since it was read in the same unit of work:
 * REPL of segments whose bytes differ, ISRT of new ones, DLET of those no longer in their
 * collection; collections never read are left as they are. An aggregate not read in the unit
 * of work is compared with the database (its root by key, its children as far as the saved
 * object has collections).
 */
public class OliviaDbTemplate {
    private final DliTemplate dli;
    private final OliviaDbMappingContext ctx;
    private final ProgramCatalog catalog;
    private final WriterLayoutHook hook;
    private final SegmentCodec codec;
    private final Long version;
    private final Map<DliProgram, Session> sessions;
    private final Map<Class<?>, int[]> aggregates;
    private final Map<String, Integer> queryPcbs;

    /** Creates a Spring Data DL/I template backed by {@code dli}, mapping context {@code ctx}, {@code catalog}, and optional layout {@code hook}. */
    public OliviaDbTemplate(
            DliTemplate dli, OliviaDbMappingContext ctx, ProgramCatalog catalog, WriterLayoutHook hook) {
        this.dli = dli;
        this.ctx = ctx;
        this.catalog = catalog;
        this.hook = hook == null ? WriterLayoutHook.NONE : hook;
        this.codec = new SegmentCodec(dli.runtime());
        this.version = null;
        this.sessions = Collections.synchronizedMap(new WeakHashMap<>());
        this.aggregates = new ConcurrentHashMap<>();
        this.queryPcbs = new ConcurrentHashMap<>();
    }

    private OliviaDbTemplate(OliviaDbTemplate base, long version) {
        this.dli = base.dli;
        this.ctx = base.ctx;
        this.catalog = base.catalog;
        this.hook = base.hook;
        this.codec = base.codec;
        this.version = version;
        this.sessions = base.sessions;
        this.aggregates = base.aggregates;
        this.queryPcbs = base.queryPcbs;
    }

    /**
     * Reads as the databases were at an OliviaDB commit version: each call (or stream) runs in a
     * read-only program scheduled at the version, outside any transaction. Updates through
     * the returned template are refused.
     */
    public OliviaDbTemplate asOf(long version) {
        return new OliviaDbTemplate(this, version);
    }

    /** Returns the Spring Data {@link OliviaDbMappingContext} for mapped segment entities. */
    public OliviaDbMappingContext getMappingContext() {
        return ctx;
    }

    /** Returns the underlying {@link DliTemplate}. */
    public DliTemplate getDliTemplate() {
        return dli;
    }

    /** Returns the {@link ProgramCatalog} describing available PSBs and PCBs. */
    public ProgramCatalog getProgramCatalog() {
        return catalog;
    }

    /** The record layout a segment type defines, in the program's runtime. */
    public SegmentLayout layout(Class<?> type) {
        return entity(type).layout(dli.runtime());
    }

    RuntimeException translate(RuntimeException e) {
        return dli.translate(e);
    }

    // Mapping and PCBs.

    @SuppressWarnings("unchecked")
    <T> OliviaDbPersistentEntity<T> entity(Class<T> type) {
        OliviaDbPersistentEntity<?> e = ctx.getRequiredPersistentEntity(type);
        if (!e.isSegment()) {
            throw new MappingException(type.getName() + " has no @Segment");
        }
        return (OliviaDbPersistentEntity<T>) e;
    }

    private OliviaDbPersistentEntity<?> rootEntity(Class<?> type) {
        OliviaDbPersistentEntity<?> e = entity(type);
        if (!e.isRoot()) {
            throw new InvalidDataAccessApiUsageException(type.getSimpleName() + " is a dependent of "
                    + e.parentType().getSimpleName() + ": aggregates are read and written by their root");
        }
        return e;
    }

    @SuppressWarnings("unchecked")
    private OliviaDbPersistentEntity<Object> childEntity(OliviaDbPersistentProperty p) {
        return (OliviaDbPersistentEntity<Object>) entity(p.getActualType());
    }

    private void tree(OliviaDbPersistentEntity<?> e, String parent, List<Senseg> out) {
        out.add(new Senseg(e.segmentName(), parent));
        SegmentCodec.check(e);
        for (OliviaDbPersistentProperty c : e.children()) {
            tree(childEntity(c), e.segmentName(), out);
        }
    }

    private int keylen(OliviaDbPersistentEntity<?> e) {
        OliviaDbPersistentProperty id = e.getIdProperty();
        int own = id == null ? 0 : id.field().length();
        int below = 0;
        for (OliviaDbPersistentProperty c : e.children()) {
            below = Math.max(below, keylen(childEntity(c)));
        }
        return own + below;
    }

    /**
     * Register an aggregate root type: its PCBs (navigation and updates by key) become part
     * of the generated program. Repositories do this for their domain types; a type used only
     * through the template must be registered before the application context has started.
     */
    public void register(Class<?> rootType) {
        pcbs(rootEntity(rootType));
    }

    private int[] pcbs(OliviaDbPersistentEntity<?> root) {
        return aggregates.computeIfAbsent(root.getType(), k -> {
            List<Senseg> ss = new ArrayList<>();
            tree(root, null, ss);
            String db = ctx.database(root);
            int kl = Math.max(keylen(root), 1);
            int nav = catalog.pcb(new PcbSpec(
                    db,
                    List.copyOf(ss),
                    null,
                    List.of(),
                    false,
                    kl,
                    "navigation of " + root.getType().getName()));
            int upd = catalog.pcb(new PcbSpec(
                    db,
                    List.copyOf(ss),
                    null,
                    List.of(),
                    false,
                    kl,
                    "updates of " + root.getType().getName()));
            return new int[] {nav, upd};
        });
    }

    private OliviaDbPersistentProperty property(OliviaDbPersistentEntity<?> e, String name) {
        OliviaDbPersistentProperty p = e.getPersistentProperty(name);
        if (p == null || p.field() == null) {
            throw new InvalidDataAccessApiUsageException(
                    e.getType().getSimpleName() + " has no field property " + name);
        }
        return p;
    }

    private List<OliviaDbPersistentProperty> viewOf(OliviaDbPersistentEntity<?> e, List<String> props) {
        Set<OliviaDbPersistentProperty> v = new LinkedHashSet<>();
        if (e.getIdProperty() != null) {
            v.add(e.getIdProperty());
        }
        for (String p : props) {
            OliviaDbPersistentProperty x = property(e, p);
            if (x.when() != null) {
                throw new InvalidDataAccessApiUsageException(e.getType().getSimpleName() + "." + p
                        + " is a variant field: a field-sensitive view cannot select by variant");
            }
            v.add(x);
        }
        return List.copyOf(v);
    }

    /**
     * Register the PCB a query shape needs (a secondary index, a field-sensitive view);
     * repositories do this for each query method when they are created.
     */
    public void prepare(OliviaDbQuery q) {
        pcbFor(q);
    }

    private int pcbFor(OliviaDbQuery q) {
        OliviaDbPersistentEntity<?> root = rootEntity(q.type);
        int[] agg = pcbs(root);
        if (q.index == null && q.view == null) {
            return agg[0];
        }
        String procseq = q.index == null ? null : indexOf(root, q.index).index();
        String id = root.getType().getName() + "|" + procseq + "|" + q.view;
        return queryPcbs.computeIfAbsent(id, k -> {
            String db = ctx.database(root);
            if (q.view == null) {
                List<Senseg> ss = new ArrayList<>();
                tree(root, null, ss);
                return catalog.pcb(new PcbSpec(
                        db,
                        List.copyOf(ss),
                        procseq,
                        List.of(),
                        false,
                        255,
                        "index " + procseq + " of " + root.getType().getName()));
            }
            List<Senfld> fs = new ArrayList<>();
            int start = 1;
            for (OliviaDbPersistentProperty p : viewOf(root, q.view)) {
                fs.add(new Senfld(p.isIdProperty() ? p.keyFieldName() : p.fieldName(), start));
                start += p.field().length();
            }
            return catalog.pcb(new PcbSpec(
                    db,
                    List.of(new Senseg(root.segmentName(), null)),
                    procseq,
                    List.copyOf(fs),
                    true,
                    procseq == null ? Math.max(keylen(root), 1) : 255,
                    "view " + q.view + " of " + root.getType().getName()));
        });
    }

    private com.oliviadb.data.Indexed indexOf(OliviaDbPersistentEntity<?> root, String property) {
        OliviaDbPersistentProperty p = property(root, property);
        if (p.indexed() == null) {
            throw new InvalidDataAccessApiUsageException(
                    root.getType().getSimpleName() + "." + property + " has no @Indexed secondary index");
        }
        return p.indexed();
    }

    // Units of work.

    private Session session(DliProgram p, boolean ro) {
        return sessions.computeIfAbsent(p, k -> new Session(this, k, ro));
    }

    private <R> R work(boolean write, Function<Session, R> w) {
        if (version != null) {
            if (write) {
                throw new InvalidDataAccessApiUsageException("updates through a template reading as of a version");
            }
            DliProgram p = dli.openAt(catalog.psb(true), version);
            return own(p, true, w);
        }
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            boolean ro = TransactionSynchronizationManager.isCurrentTransactionReadOnly();
            if (write && ro) {
                throw new InvalidDataAccessApiUsageException("an update in a read-only transaction");
            }
            DliProgram p = dli.transactionProgram(catalog.psb(ro));
            if (p != null) {
                try {
                    return w.apply(session(p, ro));
                } catch (RuntimeException e) {
                    throw translate(e);
                }
            }
        }
        return own(dli.open(catalog.psb(!write)), !write, w);
    }

    private <R> R own(DliProgram p, boolean ro, Function<Session, R> w) {
        R r;
        try {
            r = w.apply(session(p, ro));
        } catch (RuntimeException e) {
            p.abort();
            throw translate(e);
        } catch (Error e) {
            p.abort();
            throw e;
        }
        try {
            p.close();
        } catch (RuntimeException e) {
            throw translate(e);
        }
        return r;
    }

    /** A stream over rows from a session: in a transaction its program; else a program of its own, ended when the stream is closed or read to its end. */
    private <R> Stream<R> streamOf(Function<Session, Iterator<R>> rows) {
        DliProgram own = null;
        Session s;
        if (version != null) {
            own = dli.openAt(catalog.psb(true), version);
            s = session(own, true);
        } else {
            DliProgram p = null;
            boolean ro = true;
            if (TransactionSynchronizationManager.isActualTransactionActive()) {
                ro = TransactionSynchronizationManager.isCurrentTransactionReadOnly();
                p = dli.transactionProgram(catalog.psb(ro));
            }
            if (p == null) {
                own = dli.open(catalog.psb(true));
                p = own;
                ro = true;
            }
            s = session(p, ro);
        }
        DliProgram end = own;
        Iterator<R> it;
        try {
            it = rows.apply(s);
        } catch (RuntimeException e) {
            if (end != null) {
                end.abort();
            }
            throw translate(e);
        }
        Iterator<R> safe = new Iterator<>() {
            @Override
            public boolean hasNext() {
                try {
                    boolean h = it.hasNext();
                    if (!h && end != null) {
                        end.close();
                    }
                    return h;
                } catch (RuntimeException e) {
                    if (end != null) {
                        end.abort();
                    }
                    throw translate(e);
                }
            }

            @Override
            public R next() {
                if (!hasNext()) {
                    throw new NoSuchElementException();
                }
                return it.next();
            }
        };
        Stream<R> st = StreamSupport.stream(Spliterators.spliteratorUnknownSize(safe, Spliterator.ORDERED), false);
        return end == null
                ? st
                : st.onClose(() -> {
                    end.close();
                });
    }

    // Reading.

    <E> E materialize(Session s, Session.Node n, OliviaDbPersistentEntity<E> e) {
        E obj = codec.read(e, n.bytes, p -> new LazyChildList<>(s, n, p.getName(), childEntity(p)));
        s.nodes.put(obj, n);
        if (n.parent == null) {
            s.roots.put(rootId(e, n.key), n);
        }
        return obj;
    }

    private static String rootId(OliviaDbPersistentEntity<?> e, byte[] key) {
        return e.getType().getName() + "/" + HexFormat.of().formatHex(key);
    }

    private SsaList byKey(OliviaDbPersistentEntity<?> e, byte[] key) {
        OliviaDbPersistentProperty id = e.getIdProperty();
        if (id == null) {
            throw new InvalidDataAccessApiUsageException(e.getType().getSimpleName() + " has no @Key");
        }
        return SsaList.of(e.segmentName()).qualify(id.keyFieldName(), SsaList.Op.EQ, key);
    }

    private byte[] idBytes(OliviaDbPersistentEntity<?> e, Object id) {
        OliviaDbPersistentProperty p = e.getIdProperty();
        if (p == null) {
            throw new InvalidDataAccessApiUsageException(e.getType().getSimpleName() + " has no @Key");
        }
        if (id == null) {
            throw new InvalidDataAccessApiUsageException("the key must not be null");
        }
        return codec.encodeValue(p, id);
    }

    /** The aggregate with this root key (one qualified GU); its collections are read when first used. */
    public <T> Optional<T> findById(Class<T> type, Object id) {
        OliviaDbPersistentEntity<T> e = entity(type);
        rootEntity(type);
        byte[] key = idBytes(e, id);
        int pcb = pcbs(e)[1];
        return work(false, s -> {
            byte[] io = s.io(pcb);
            DliStatus st = s.call(pcb, "GU", io, byKey(e, key), "findById");
            if (!Session.found(st)) {
                return Optional.empty();
            }
            Session.Node n = new Session.Node(e, null, key, 1, Arrays.copyOf(io, e.length()), pcb);
            s.state(pcb).last = n;
            return Optional.of(materialize(s, n, e));
        });
    }

    /** Returns {@code true} if a root entity of {@code type} with key {@code id} exists. */
    public boolean existsById(Class<?> type, Object id) {
        OliviaDbPersistentEntity<?> e = rootEntity(type);
        byte[] key = idBytes(e, id);
        int pcb = pcbs(e)[1];
        return work(false, s -> Session.found(s.call(pcb, "GU", s.io(pcb), byKey(e, key), "existsById")));
    }

    /** The query's plan: the root SSA with its qualification, the view, the filter. */
    record Plan(
            OliviaDbPersistentEntity<?> entity,
            SsaList ssa,
            int length,
            List<OliviaDbPersistentProperty> view,
            int keyLen,
            Predicate<Function<String, Object>> filter,
            SegmentCodec codec) {
        byte[] key(byte[] b) {
            return view == null ? SegmentCodec.key(entity, b) : Arrays.copyOf(b, keyLen);
        }

        boolean accepts(byte[] b) {
            if (filter == null) {
                return true;
            }
            Map<String, Object> v = view == null ? codec.values(entity, b) : codec.viewValues(view, b);
            return filter.test(v::get);
        }
    }

    private Plan plan(OliviaDbQuery q) {
        OliviaDbPersistentEntity<?> e = rootEntity(q.type);
        SsaList ssa = SsaList.of(e.segmentName());
        boolean first = true;
        List<Object[]> terms = new ArrayList<>();
        for (OliviaDbQuery.Term t : q.terms) {
            OliviaDbPersistentProperty p = property(e, t.property());
            String field;
            if (q.index != null) {
                if (!t.property().equals(q.index)) {
                    throw new InvalidDataAccessApiUsageException("a query in the sequence of the index on " + q.index
                            + " qualifies only on it, not on " + t.property());
                }
                field = indexOf(e, q.index).field();
            } else {
                if (!p.isIdProperty()) {
                    throw new InvalidDataAccessApiUsageException(
                            t.property() + " is neither the key nor read by its index: filter on it instead");
                }
                field = p.keyFieldName();
            }
            switch (t.op()) {
                case PREFIX -> {
                    byte[] pre = com.oliviadb.dli.Text.encode(String.valueOf(t.value()), dli.runtime().charset);
                    int len = p.field().length();
                    if (p.field().type() != com.oliviadb.dli.mapping.FieldType.CHAR || pre.length > len) {
                        throw new InvalidDataAccessApiUsageException(
                                t.property() + ": a prefix needs a character field at least as long as the prefix");
                    }
                    byte[] lo = Arrays.copyOf(pre, len);
                    byte[] hi = Arrays.copyOf(pre, len);
                    Arrays.fill(hi, pre.length, len, (byte) 0xFF);
                    terms.add(new Object[] {field, SsaList.Op.GE, lo});
                    terms.add(new Object[] {field, SsaList.Op.LE, hi});
                }
                case EQ -> terms.add(new Object[] {field, SsaList.Op.EQ, codec.encodeValue(p, t.value())});
                case GT -> terms.add(new Object[] {field, SsaList.Op.GT, codec.encodeValue(p, t.value())});
                case GE -> terms.add(new Object[] {field, SsaList.Op.GE, codec.encodeValue(p, t.value())});
                case LT -> terms.add(new Object[] {field, SsaList.Op.LT, codec.encodeValue(p, t.value())});
                case LE -> terms.add(new Object[] {field, SsaList.Op.LE, codec.encodeValue(p, t.value())});
                default -> throw new IllegalStateException("query operator " + t.op() + " not handled");
            }
        }
        if (q.after != null) {
            if (q.index != null) {
                throw new InvalidDataAccessApiUsageException(
                        "keyset positions are for queries in key sequence, not in an index's");
            }
            OliviaDbPersistentProperty id = e.getIdProperty();
            terms.add(new Object[] {id.keyFieldName(), SsaList.Op.GT, idBytes(e, q.after)});
        }
        for (Object[] t : terms) {
            if (first) {
                ssa.qualify((String) t[0], (SsaList.Op) t[1], (byte[]) t[2]);
            } else {
                ssa.and((String) t[0], (SsaList.Op) t[1], (byte[]) t[2]);
            }
            first = false;
        }
        if (q.view == null) {
            return new Plan(e, ssa, e.length(), null, 0, q.filter, codec);
        }
        List<OliviaDbPersistentProperty> v = viewOf(e, q.view);
        int len = v.stream().mapToInt(p -> p.field().length()).sum();
        int kl = e.getIdProperty() == null ? 0 : e.getIdProperty().field().length();
        return new Plan(e, ssa, len, v, kl, q.filter, codec);
    }

    /** The roots of a query, after its offset and up to its limit. */
    private final class Rows implements Iterator<Session.Node> {
        final Session s;
        final OliviaDbQuery q;
        final Session.RootCursor cur;
        long n;
        Session.Node ahead;

        Rows(Session s, OliviaDbQuery q) {
            this.s = s;
            this.q = q;
            Plan plan = plan(q);
            int pcb = pcbFor(q);
            Session.RootCursor rc = q.continuation == null ? null : s.pages.remove(q.continuation);
            long skip = q.offset;
            if (rc != null && rc.pcb == pcb && rc.delivered == q.offset) {
                skip = 0;
            } else {
                rc = new Session.RootCursor(plan, pcb);
            }
            cur = rc;
            for (long k = 0; k < skip; k++) {
                if (s.next(cur) == null) {
                    break;
                }
            }
        }

        @Override
        public boolean hasNext() {
            if (ahead != null) {
                return true;
            }
            if (q.limit >= 0 && n >= q.limit) {
                if (q.continuation != null) {
                    s.pages.put(q.continuation, cur);
                }
                return false;
            }
            ahead = s.next(cur);
            return ahead != null;
        }

        @Override
        public Session.Node next() {
            if (!hasNext()) {
                throw new NoSuchElementException();
            }
            Session.Node r = ahead;
            ahead = null;
            n++;
            return r;
        }

        /** Whether a root follows the limit: read one ahead and give it back. */
        boolean more() {
            Session.Node x = s.next(cur);
            if (x == null) {
                return false;
            }
            cur.pushed = x;
            cur.delivered--;
            return true;
        }
    }

    private Iterator<Session.Node> rows(Session s, OliviaDbQuery q) {
        return new Rows(s, q);
    }

    /** Rows of a query up to its limit, and whether more follow (one root is read ahead). */
    public record Chunk<R>(List<R> content, boolean hasNext) {}

    /** Executes {@code q} and returns one page {@link Chunk} with a {@code hasNext} indicator. */
    @SuppressWarnings("unchecked")
    public <T> Chunk<T> chunk(OliviaDbQuery q) {
        OliviaDbPersistentEntity<T> e = (OliviaDbPersistentEntity<T>) rootEntity(q.type);
        Plan plan = q.view == null ? null : plan(q);
        return work(false, s -> {
            Rows r = new Rows(s, q);
            List<T> out = new ArrayList<>();
            while (r.hasNext()) {
                Session.Node n = r.next();
                out.add(plan == null ? materialize(s, n, e) : (T) codec.viewValues(plan.view(), n.bytes));
            }
            boolean more = q.limit >= 0 && r.more();
            if (q.continuation != null) {
                s.pages.put(q.continuation, r.cur);
            }
            return new Chunk<>(out, more);
        });
    }

    private static <A, B> Iterator<B> map(Iterator<A> it, Function<A, B> f) {
        return new Iterator<>() {
            @Override
            public boolean hasNext() {
                return it.hasNext();
            }

            @Override
            public B next() {
                return f.apply(it.next());
            }
        };
    }

    /** The aggregates a query selects, read as the stream is consumed. */
    @SuppressWarnings("unchecked")
    public <T> Stream<T> stream(OliviaDbQuery q) {
        if (q.view != null) {
            throw new InvalidDataAccessApiUsageException("a query with a view gives rows: use streamView");
        }
        OliviaDbPersistentEntity<T> e = (OliviaDbPersistentEntity<T>) rootEntity(q.type);
        pcbFor(q);
        return streamOf(s -> map(rows(s, q), n -> materialize(s, n, e)));
    }

    /** The aggregates a query selects, as a list (read in one unit of work). */
    @SuppressWarnings("unchecked")
    public <T> List<T> list(OliviaDbQuery q) {
        if (q.view != null) {
            throw new InvalidDataAccessApiUsageException("a query with a view gives rows: use listView");
        }
        OliviaDbPersistentEntity<T> e = (OliviaDbPersistentEntity<T>) rootEntity(q.type);
        return work(false, s -> {
            List<T> out = new ArrayList<>();
            rows(s, q).forEachRemaining(n -> out.add(materialize(s, n, e)));
            return out;
        });
    }

    /** The rows of a query with a field-sensitive view: property name to value. */
    public Stream<Map<String, Object>> streamView(OliviaDbQuery q) {
        Plan plan = plan(q);
        pcbFor(q);
        return streamOf(s -> map(rows(s, q), n -> codec.viewValues(plan.view(), n.bytes)));
    }

    /** Executes a field-sensitive view query {@code q} and returns each row as a property-name map. */
    public List<Map<String, Object>> listView(OliviaDbQuery q) {
        Plan plan = plan(q);
        return work(false, s -> {
            List<Map<String, Object>> out = new ArrayList<>();
            rows(s, q).forEachRemaining(n -> out.add(codec.viewValues(plan.view(), n.bytes)));
            return out;
        });
    }

    /** How many roots a query selects (its calls read them all). */
    public long count(OliviaDbQuery q) {
        return work(false, s -> {
            long c = 0;
            for (Iterator<Session.Node> it = rows(s, q); it.hasNext(); it.next()) {
                c++;
            }
            return c;
        });
    }

    // Writing.

    /** Save an aggregate: what changed is written (REPL, ISRT, DLET); a root whose key does not exist is inserted. */
    public <T> T save(T aggregate) {
        work(true, s -> {
            saveRoot(s, aggregate, false);
            return null;
        });
        return aggregate;
    }

    /** Insert a new aggregate: ISRT of the root and of every segment of its collections (an existing key is a duplicate). */
    public <T> T insert(T aggregate) {
        work(true, s -> {
            saveRoot(s, aggregate, true);
            return null;
        });
        return aggregate;
    }

    /** Delete an aggregate: DLET of its root (its dependents go with it). Nothing when the key does not exist. */
    public void delete(Object aggregate) {
        OliviaDbPersistentEntity<?> e = rootEntity(aggregate.getClass());
        deleteKey(e, codec.key(e, aggregate));
    }

    /** Deletes the root entity of {@code type} with key {@code id} and its dependent segments. */
    public void deleteById(Class<?> type, Object id) {
        OliviaDbPersistentEntity<?> e = rootEntity(type);
        deleteKey(e, idBytes(e, id));
    }

    private void deleteKey(OliviaDbPersistentEntity<?> e, byte[] key) {
        int pcb = pcbs(e)[1];
        work(true, s -> {
            byte[] io = s.io(pcb);
            if (!Session.found(s.call(pcb, "GHU", io, byKey(e, key), "delete"))) {
                return null;
            }
            update(s, pcb, "DLET", Arrays.copyOf(io, e.length()), SsaList.none(), null);
            s.roots.remove(rootId(e, key));
            return null;
        });
    }

    private void update(
            Session s, int pcb, String func, byte[] bytes, SsaList ssas, OliviaDbPersistentEntity<?> layoutOf) {
        if (layoutOf != null) {
            SegmentLayout l = layoutOf.layout(dli.runtime());
            hook.beforeWrite(s.program, pcb, func, l, l.variantOf(bytes));
        }
        DliStatus st = s.call(pcb, func, bytes.clone(), ssas, func);
        if (!st.ok()) {
            throw DliException.of(
                    st,
                    func + " " + (layoutOf == null ? "" : layoutOf.segmentName()) + " on PCB " + pcb + " of "
                            + s.program.psb());
        }
    }

    private void saveRoot(Session s, Object obj, boolean insertOnly) {
        OliviaDbPersistentEntity<?> e = rootEntity(obj.getClass());
        int pcb = pcbs(e)[1];
        byte[] key = codec.key(e, obj);
        Session.Node n = s.nodes.get(obj);
        if (n == null || n.parent != null || !Arrays.equals(n.key, key)) {
            n = s.roots.get(rootId(e, key));
        }
        boolean fresh = false;
        if (insertOnly) {
            n = insertSegment(s, pcb, null, e, obj, List.of());
            fresh = true;
        } else if (n == null) {
            byte[] io = s.io(pcb);
            if (Session.found(s.call(pcb, "GHU", io, byKey(e, key), "save"))) {
                n = new Session.Node(e, null, key, 1, Arrays.copyOf(io, e.length()), pcb);
                s.state(pcb).last = n;
                replace(s, pcb, n, obj, true);
            } else {
                n = insertSegment(s, pcb, null, e, obj, List.of());
                fresh = true;
            }
        } else {
            replace(s, pcb, n, obj, false);
        }
        saveChildren(s, pcb, n, obj, fresh);
        s.nodes.put(obj, n);
        s.roots.put(rootId(e, key), n);
    }

    /** REPL of a node's segment when the object's bytes differ from the bytes read. */
    private void replace(Session s, int pcb, Session.Node n, Object obj, boolean held) {
        byte[] b = codec.write(n.entity, obj, n.bytes);
        if (Arrays.equals(b, n.bytes)) {
            return;
        }
        if (!Arrays.equals(SegmentCodec.key(n.entity, b), n.key)) {
            throw new InvalidDataAccessApiUsageException(n.entity.segmentName() + " " + n.describe()
                    + ": the key of a segment cannot change (delete it and insert another)");
        }
        if (!held) {
            s.positionAt(n, pcb, true, n);
        }
        update(s, pcb, "REPL", b, SsaList.none(), n.entity);
        n.bytes = b;
        s.state(pcb).last = n;
    }

    private Session.Node insertSegment(
            Session s,
            int pcb,
            Session.Node parent,
            OliviaDbPersistentEntity<?> e,
            Object obj,
            List<Session.Node> siblings) {
        byte[] b = codec.write(e, obj, null);
        SsaList ssas;
        if (parent == null) {
            ssas = SsaList.of(e.segmentName());
        } else if (Session.simplePath(parent)) {
            ssas = s.pathSsas(parent).ssa(e.segmentName());
        } else {
            s.positionAt(parent, pcb, false, parent);
            ssas = SsaList.of(parent.entity.segmentName()).commands("V").ssa(e.segmentName());
        }
        update(s, pcb, "ISRT", b, ssas, e);
        byte[] key = SegmentCodec.key(e, b);
        int occ = 1
                + (int) siblings.stream().filter(x -> Arrays.equals(x.key, key)).count();
        Session.Node n = new Session.Node(e, parent, key, occ, b, pcb);
        s.state(pcb).last = n;
        return n;
    }

    private static final Comparator<byte[]> UNSIGNED = Arrays::compareUnsigned;

    private void saveChildren(Session s, int pcb, Session.Node n, Object obj, boolean fresh) {
        var acc = n.entity.getPropertyAccessor(obj);
        for (OliviaDbPersistentProperty c : n.entity.children()) {
            OliviaDbPersistentEntity<Object> ce = childEntity(c);
            Object v = acc.getProperty(c);
            if (v instanceof LazyChildList<?> l && l.parent == n && !l.touched()) {
                continue;
            }
            Session.Children ch = n.children(c.getName());
            if (v == null) {
                if (fresh) {
                    ch.complete = true;
                    continue;
                }
                throw new InvalidDataAccessApiUsageException(n.entity.getType().getSimpleName() + "." + c.getName()
                        + " is null: give an empty list to delete the children");
            }
            List<?> list = (List<?>) v;
            if (fresh) {
                for (Object el : list) {
                    Session.Node x = insertSegment(s, pcb, n, ce, el, ch.nodes);
                    ch.nodes.add(x);
                    saveChildren(s, pcb, x, el, true);
                    s.nodes.put(el, x);
                }
                ch.complete = true;
                ch.cursor = null;
                continue;
            }
            // The children as stored: read the rest of them first.
            if (!ch.complete) {
                Session.ChildCursor cur = ch.cursor != null ? ch.cursor : new Session.ChildCursor(n, ce, ch);
                for (Session.Node x; (x = s.next(cur)) != null; ) {
                    ch.nodes.add(x);
                }
                ch.complete = true;
                ch.cursor = null;
            }
            List<Session.Node> old = new ArrayList<>(ch.nodes);
            Map<Session.Node, Boolean> used = new IdentityHashMap<>();
            List<Session.Node> match = new ArrayList<>();
            for (Object el : list) {
                Session.Node m = s.nodes.get(el);
                match.add(m != null && m.parent == n && old.contains(m) && used.put(m, true) == null ? m : null);
            }
            for (int i = 0; i < list.size(); i++) {
                if (match.get(i) != null) {
                    continue;
                }
                byte[] k = codec.key(ce, list.get(i));
                int occ = 1;
                for (int j = 0; j < i; j++) {
                    if (Arrays.equals(codec.key(ce, list.get(j)), k)) {
                        occ++;
                    }
                }
                for (Session.Node o : old) {
                    if (!used.containsKey(o) && Arrays.equals(o.key, k) && o.occurrence == occ) {
                        used.put(o, true);
                        match.set(i, o);
                        break;
                    }
                }
            }
            // DLET of the occurrences no longer in the collection, last first.
            List<Session.Node> keep = new ArrayList<>();
            for (int i = old.size() - 1; i >= 0; i--) {
                Session.Node o = old.get(i);
                if (used.containsKey(o)) {
                    keep.add(0, o);
                    continue;
                }
                s.positionAt(o, pcb, true, o);
                update(s, pcb, "DLET", o.bytes, SsaList.none(), null);
            }
            renumber(keep);
            List<Session.Node> now = new ArrayList<>(keep);
            for (int i = 0; i < list.size(); i++) {
                Object el = list.get(i);
                Session.Node m = match.get(i);
                if (m != null) {
                    replace(s, pcb, m, el, false);
                    saveChildren(s, pcb, m, el, false);
                } else {
                    m = insertSegment(s, pcb, n, ce, el, now);
                    now.add(m);
                    saveChildren(s, pcb, m, el, true);
                }
                s.nodes.put(el, m);
            }
            // The stored order: by key (occurrences with the same key in insertion order).
            if (ce.getIdProperty() != null) {
                now.sort((a, b) -> UNSIGNED.compare(a.key, b.key));
            }
            renumber(now);
            ch.nodes.clear();
            ch.nodes.addAll(now);
            ch.complete = true;
            ch.cursor = null;
        }
    }

    private static void renumber(List<Session.Node> ns) {
        for (int i = 0; i < ns.size(); i++) {
            int occ = 1;
            for (int j = 0; j < i; j++) {
                if (Arrays.equals(ns.get(j).key, ns.get(i).key)) {
                    occ++;
                }
            }
            ns.get(i).occurrence = occ;
        }
    }
}
