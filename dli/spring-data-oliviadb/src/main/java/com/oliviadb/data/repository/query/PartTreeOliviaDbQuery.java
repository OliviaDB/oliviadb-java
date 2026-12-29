// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.repository.query;

import com.oliviadb.data.OliviaDbQuery;
import com.oliviadb.data.OliviaDbTemplate;
import com.oliviadb.data.mapping.OliviaDbPersistentEntity;
import com.oliviadb.data.mapping.OliviaDbPersistentProperty;
import com.oliviadb.dli.Text;
import com.oliviadb.dli.mapping.FieldType;
import java.lang.reflect.Constructor;
import java.lang.reflect.RecordComponent;
import java.math.BigDecimal;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.springframework.core.DefaultParameterNameDiscoverer;
import org.springframework.dao.IncorrectResultSizeDataAccessException;
import org.springframework.dao.InvalidDataAccessApiUsageException;
import org.springframework.data.domain.KeysetScrollPosition;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.OffsetScrollPosition;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.ScrollPosition;
import org.springframework.data.domain.SliceImpl;
import org.springframework.data.domain.Sort;
import org.springframework.data.domain.Window;
import org.springframework.data.projection.ProjectionFactory;
import org.springframework.data.repository.query.ParametersParameterAccessor;
import org.springframework.data.repository.query.QueryCreationException;
import org.springframework.data.repository.query.RepositoryQuery;
import org.springframework.data.repository.query.ResultProcessor;
import org.springframework.data.repository.query.ReturnedType;
import org.springframework.data.repository.query.parser.Part;
import org.springframework.data.repository.query.parser.PartTree;
import org.springframework.data.support.PageableExecutionUtils;

/**
 * A query derived from a method name ({@code findBy<Property><Operator>...}) as DL/I calls.
 *
 * <p>Plan, chosen when the repository is created: conditions on the root's key (equal,
 * greater, less, between, starting with) become the qualification of the root SSA on the
 * key field; else conditions on an {@code @Indexed} property read in that secondary index's
 * sequence (a PCB with PROCSEQ) qualified on its search field; the other conditions filter
 * what the calls return. A query with neither (or with {@code Or}) reads every root and is
 * refused unless the method has {@code @Scan}, with a message naming the method.
 *
 * <p>Results: an aggregate, {@code Optional}, {@code List}, {@code Stream}, {@code Slice},
 * {@code Page} (with a {@code Pageable}; within a unit of work the next page goes on from the
 * PCB's position), {@code Window} (with a {@code ScrollPosition}: keyset positions qualify on
 * the key, offset positions skip), count and exists. A closed interface or DTO projection
 * reads only its properties: a PCB with field sensitivity (SENFLD) for them.
 */
public class PartTreeOliviaDbQuery implements RepositoryQuery {
    private static final Set<Part.Type> CHEAP = EnumSet.of(
            Part.Type.SIMPLE_PROPERTY,
            Part.Type.GREATER_THAN,
            Part.Type.GREATER_THAN_EQUAL,
            Part.Type.LESS_THAN,
            Part.Type.LESS_THAN_EQUAL,
            Part.Type.BETWEEN,
            Part.Type.STARTING_WITH,
            Part.Type.AFTER,
            Part.Type.BEFORE);
    private static final Set<Part.Type> FILTERS = EnumSet.of(
            Part.Type.SIMPLE_PROPERTY,
            Part.Type.NEGATING_SIMPLE_PROPERTY,
            Part.Type.GREATER_THAN,
            Part.Type.GREATER_THAN_EQUAL,
            Part.Type.LESS_THAN,
            Part.Type.LESS_THAN_EQUAL,
            Part.Type.BETWEEN,
            Part.Type.AFTER,
            Part.Type.BEFORE,
            Part.Type.STARTING_WITH,
            Part.Type.ENDING_WITH,
            Part.Type.CONTAINING,
            Part.Type.NOT_CONTAINING,
            Part.Type.IN,
            Part.Type.NOT_IN,
            Part.Type.IS_NULL,
            Part.Type.IS_NOT_NULL);

    private record Bound(Part part, OliviaDbPersistentProperty prop, int arg) {}

    private final OliviaDbQueryMethod method;
    private final OliviaDbTemplate t;
    private final ProjectionFactory pf;
    private final OliviaDbPersistentEntity<?> root;
    private final PartTree tree;
    private final String name;
    private final List<List<Bound>> ors = new ArrayList<>();
    private final List<Bound> ssa = new ArrayList<>();
    private final String index;
    private final List<String> view;
    private final boolean keyEquals;
    private final Charset cs;

    /** Compiles a Spring Data derived query {@code method} into an executable DL/I query backed by {@code t}. */
    public PartTreeOliviaDbQuery(OliviaDbQueryMethod method, OliviaDbTemplate t, ProjectionFactory pf) {
        this.method = method;
        this.t = t;
        this.pf = pf;
        this.cs = t.getDliTemplate().runtime().charset;
        this.name = method.getMethod().getDeclaringClass().getSimpleName() + "." + method.getName();
        this.root = t.getMappingContext()
                .getRequiredPersistentEntity(method.getEntityInformation().getJavaType());
        try {
            this.tree = new PartTree(method.getName(), root.getType());
        } catch (RuntimeException e) {
            throw QueryCreationException.create(method, e);
        }
        if (tree.isDelete()) {
            refuse("delete queries are not derived: delete aggregates with delete or deleteById");
        }
        int arg = 0;
        for (PartTree.OrPart or : tree) {
            List<Bound> and = new ArrayList<>();
            for (Part p : or) {
                if (p.getProperty().hasNext()) {
                    refuse(p.getProperty().toDotPath() + ": derived queries select roots by the root's own fields");
                }
                OliviaDbPersistentProperty prop =
                        root.getPersistentProperty(p.getProperty().getSegment());
                if (prop == null || prop.field() == null) {
                    refuse(p.getProperty().getSegment() + " is not a field of "
                            + root.getType().getSimpleName());
                }
                if (!FILTERS.contains(p.getType())) {
                    refuse(p.getType() + " on " + prop.getName() + " is not supported");
                }
                if (prop.when() != null) {
                    refuse(prop.getName() + " is a variant field; select by its discriminator and filter in Java");
                }
                and.add(new Bound(p, prop, arg));
                arg += p.getNumberOfArguments();
            }
            ors.add(and);
        }
        String idx = null;
        if (ors.size() == 1) {
            List<Bound> and = ors.get(0);
            for (Bound b : and) {
                if (b.prop.isIdProperty() && cheap(b)) {
                    ssa.add(b);
                }
            }
            if (ssa.isEmpty()) {
                for (Bound b : and) {
                    if (b.prop.indexed() != null && cheap(b) && (idx == null || idx.equals(b.prop.getName()))) {
                        idx = b.prop.getName();
                        ssa.add(b);
                    }
                }
            }
        }
        this.index = idx;
        if (ssa.isEmpty() && !method.isScan()) {
            OliviaDbPersistentProperty id = root.getIdProperty();
            refuse("no cheap plan: "
                    + (ors.size() > 1
                            ? "Or reads every root"
                            : "it qualifies neither on the key" + (id == null ? "" : " (" + id.getName() + ")")
                                    + " nor on an @Indexed property")
                    + ", so it would read every root of " + root.segmentName()
                    + "; annotate the method with @Scan to allow that");
        }
        this.keyEquals = ssa.size() == 1
                && index == null
                && ssa.get(0).part.getType() == Part.Type.SIMPLE_PROPERTY
                && ors.get(0).size() == 1;
        checkSort(tree.getSort());
        // A closed projection reads its properties only (and those the filter needs).
        ReturnedType rt = method.getResultProcessor().getReturnedType();
        List<String> v = null;
        if (rt.isProjecting()
                && rt.hasInputProperties()
                && !method.getParameters().hasDynamicProjection()
                && !tree.isCountProjection()
                && !tree.isExistsProjection()) {
            Set<String> props = new LinkedHashSet<>();
            for (String p : rt.getInputProperties()) {
                OliviaDbPersistentProperty x = root.getPersistentProperty(p);
                if (x == null) {
                    refuse("the projection's property " + p + " is not a property of "
                            + root.getType().getSimpleName());
                }
                if (x.isChild()) {
                    refuse("the projection includes the collection " + p
                            + ": return the aggregate to read its children");
                }
                if (x.when() != null) {
                    refuse("the projection includes the variant field " + p + ": return the aggregate");
                }
                props.add(p);
            }
            for (List<Bound> and : ors) {
                for (Bound b : and) {
                    if (!ssa.contains(b) || index != null) {
                        props.add(b.prop.getName());
                    }
                }
            }
            v = List.copyOf(props);
        }
        this.view = v;
        try {
            t.prepare(shape());
        } catch (RuntimeException e) {
            throw QueryCreationException.create(method, e);
        }
    }

    private void refuse(String why) {
        throw QueryCreationException.create(method, name + ": " + why);
    }

    private boolean cheap(Bound b) {
        if (!CHEAP.contains(b.part.getType()) || b.part.shouldIgnoreCase() == Part.IgnoreCaseType.ALWAYS) {
            return false;
        }
        return b.part.getType() != Part.Type.STARTING_WITH || b.prop.field().type() == FieldType.CHAR;
    }

    private void checkSort(Sort sort) {
        for (Sort.Order o : sort) {
            String natural = index != null
                    ? index
                    : root.getIdProperty() == null ? null : root.getIdProperty().getName();
            if (!o.getProperty().equals(natural) || !o.isAscending() || o.isIgnoreCase()) {
                throw new InvalidDataAccessApiUsageException(name + ": roots come in "
                        + (index != null ? "the sequence of the index on " + index : "key sequence") + "; sorting by "
                        + o + " is not done by the database");
            }
        }
    }

    @Override
    public OliviaDbQueryMethod getQueryMethod() {
        return method;
    }

    private OliviaDbQuery shape() {
        OliviaDbQuery q = OliviaDbQuery.of(root.getType());
        if (index != null) {
            q = q.index(index);
        }
        if (view != null) {
            q = q.view(view);
        }
        return q;
    }

    private OliviaDbQuery query(ParametersParameterAccessor acc) {
        OliviaDbQuery q = shape();
        Object[] a = bindable(acc);
        for (Bound b : ssa) {
            Object x = a[b.arg];
            String p = b.prop.getName();
            q = switch (b.part.getType()) {
                case SIMPLE_PROPERTY -> q.where(p, OliviaDbQuery.Op.EQ, x);
                case GREATER_THAN, AFTER -> q.where(p, OliviaDbQuery.Op.GT, x);
                case GREATER_THAN_EQUAL -> q.where(p, OliviaDbQuery.Op.GE, x);
                case LESS_THAN, BEFORE -> q.where(p, OliviaDbQuery.Op.LT, x);
                case LESS_THAN_EQUAL -> q.where(p, OliviaDbQuery.Op.LE, x);
                case BETWEEN -> q.where(p, OliviaDbQuery.Op.GE, x).where(p, OliviaDbQuery.Op.LE, a[b.arg + 1]);
                case STARTING_WITH -> q.where(p, OliviaDbQuery.Op.PREFIX, x);
                default -> throw new IllegalStateException(b.part.getType().toString());
            };
        }
        // Everything not in the SSA is a filter (Or: any branch whose terms all hold).
        List<List<Predicate<Function<String, Object>>>> branches = new ArrayList<>();
        boolean any = false;
        for (List<Bound> and : ors) {
            List<Predicate<Function<String, Object>>> ps = new ArrayList<>();
            for (Bound b : and) {
                if (ors.size() == 1 && ssa.contains(b)) {
                    continue;
                }
                ps.add(predicate(b, a));
                any = true;
            }
            branches.add(ps);
        }
        if (any) {
            q = q.filter(get -> branches.stream().anyMatch(ps -> ps.stream().allMatch(p -> p.test(get))));
        }
        return q;
    }

    /** Compare as the database would: characters by their bytes in the program's character set, numbers by value. */
    private int compare(OliviaDbPersistentProperty prop, Object v, Object arg) {
        if (v instanceof String s && arg instanceof String x) {
            int len = Math.max(s.length(), x.length());
            return Arrays.compareUnsigned(pad(s, len), pad(x, len));
        }
        if (v instanceof Number n && arg instanceof Number m) {
            return decimal(n).compareTo(decimal(m));
        }
        if (v instanceof byte[] b && arg instanceof byte[] c) {
            return Arrays.compareUnsigned(b, c);
        }
        throw new InvalidDataAccessApiUsageException(name + ": cannot compare " + prop.getName() + " with a "
                + (arg == null ? "null" : arg.getClass().getSimpleName()));
    }

    private byte[] pad(String s, int len) {
        return Text.encode(s + " ".repeat(len - s.length()), cs);
    }

    private static BigDecimal decimal(Number n) {
        return n instanceof BigDecimal d
                ? d
                : n instanceof Double || n instanceof Float
                        ? BigDecimal.valueOf(n.doubleValue())
                        : BigDecimal.valueOf(n.longValue());
    }

    private boolean same(OliviaDbPersistentProperty prop, Object v, Object arg, boolean ignoreCase) {
        if (v == null || arg == null) {
            return v == arg;
        }
        if (ignoreCase && v instanceof String s && arg instanceof String x) {
            return s.equalsIgnoreCase(x);
        }
        return compare(prop, v, arg) == 0;
    }

    private Predicate<Function<String, Object>> predicate(Bound b, Object[] a) {
        String p = b.prop.getName();
        OliviaDbPersistentProperty prop = b.prop;
        Object x = b.part.getNumberOfArguments() > 0 ? a[b.arg] : null;
        boolean ic = b.part.shouldIgnoreCase() != Part.IgnoreCaseType.NEVER;
        return switch (b.part.getType()) {
            case SIMPLE_PROPERTY -> g -> same(prop, g.apply(p), x, ic);
            case NEGATING_SIMPLE_PROPERTY -> g -> !same(prop, g.apply(p), x, ic);
            case GREATER_THAN, AFTER -> g -> g.apply(p) != null && compare(prop, g.apply(p), x) > 0;
            case GREATER_THAN_EQUAL -> g -> g.apply(p) != null && compare(prop, g.apply(p), x) >= 0;
            case LESS_THAN, BEFORE -> g -> g.apply(p) != null && compare(prop, g.apply(p), x) < 0;
            case LESS_THAN_EQUAL -> g -> g.apply(p) != null && compare(prop, g.apply(p), x) <= 0;
            case BETWEEN ->
                g -> g.apply(p) != null
                        && compare(prop, g.apply(p), x) >= 0
                        && compare(prop, g.apply(p), a[b.arg + 1]) <= 0;
            case STARTING_WITH -> g -> text(g.apply(p), ic).startsWith(text(x, ic));
            case ENDING_WITH -> g -> text(g.apply(p), ic).endsWith(text(x, ic));
            case CONTAINING -> g -> text(g.apply(p), ic).contains(text(x, ic));
            case NOT_CONTAINING -> g -> !text(g.apply(p), ic).contains(text(x, ic));
            case IN -> g -> values(x).stream().anyMatch(y -> same(prop, g.apply(p), y, ic));
            case NOT_IN -> g -> values(x).stream().noneMatch(y -> same(prop, g.apply(p), y, ic));
            case IS_NULL -> g -> g.apply(p) == null;
            case IS_NOT_NULL -> g -> g.apply(p) != null;
            default -> throw new IllegalStateException(b.part.getType().toString());
        };
    }

    private static String text(Object o, boolean ic) {
        String s = String.valueOf(o);
        return ic ? s.toUpperCase() : s;
    }

    private static Collection<?> values(Object x) {
        if (x instanceof Collection<?> c) {
            return c;
        }
        if (x instanceof Object[] arr) {
            return Arrays.asList(arr);
        }
        return List.of(x);
    }

    @Override
    public Object execute(Object[] parameters) {
        ParametersParameterAccessor acc = new ParametersParameterAccessor(method.getParameters(), parameters);
        ResultProcessor processor = method.getResultProcessor().withDynamicProjection(acc);
        int asOf = method.asOfIndex();
        OliviaDbTemplate tt = asOf < 0 ? t : t.asOf(((Number) parameters[asOf]).longValue());
        checkSort(acc.getSort());
        OliviaDbQuery q = query(acc);
        Integer max = tree.getMaxResults();
        Limit lim = acc.getLimit();
        long limit = max != null ? max : lim.isLimited() ? lim.max() : -1;
        if (tree.isCountProjection()) {
            return tt.count(q);
        }
        if (tree.isExistsProjection()) {
            return !tt.chunk(q.limit(1)).content().isEmpty();
        }
        Function<Object, Object> out = row -> convert(row, processor);
        if (method.isScrollQuery()) {
            return window(tt, q, acc.getScrollPosition(), limit, out);
        }
        if (method.isSliceQuery() || method.isPageQuery()) {
            Pageable p = acc.getPageable();
            if (p.isPaged()) {
                checkSort(p.getSort());
                long size = limit >= 0 ? Math.min(limit, p.getPageSize()) : p.getPageSize();
                OliviaDbQuery pq = q.skip(p.getOffset())
                        .limit(size)
                        .continuation(List.of(method.getMethod(), Arrays.asList(bindable(acc))));
                OliviaDbTemplate.Chunk<?> c = tt.chunk(pq);
                List<Object> content = c.content().stream().map(out).toList();
                if (method.isSliceQuery()) {
                    return new SliceImpl<>(content, p, c.hasNext());
                }
                OliviaDbQuery all = q;
                return PageableExecutionUtils.getPage(content, p, () -> tt.count(all));
            }
        }
        if (limit >= 0) {
            q = q.limit(limit);
        }
        if (method.isStreamQuery()) {
            Stream<?> s = view != null ? tt.streamView(q) : tt.stream(q);
            return s.map(out);
        }
        if (method.isCollectionQuery() || method.isSliceQuery() || method.isPageQuery()) {
            List<?> rows = view != null ? tt.listView(q) : tt.list(q);
            List<Object> content = rows.stream().map(out).toList();
            if (method.isSliceQuery()) {
                return new SliceImpl<>(content, acc.getPageable(), false);
            }
            if (method.isPageQuery()) {
                return PageableExecutionUtils.getPage(content, acc.getPageable(), () -> content.size());
            }
            return content;
        }
        // One result: an equal key selects at most one root; otherwise more than one is an error.
        q = q.limit(keyEquals || limit == 1 ? 1 : 2);
        List<?> rows = view != null ? tt.listView(q) : tt.list(q);
        if (rows.size() > 1) {
            throw new IncorrectResultSizeDataAccessException(name + ": more than one result", 1);
        }
        Object r = rows.isEmpty() ? null : out.apply(rows.get(0));
        return method.getReturnedObjectType() == Optional.class ? Optional.ofNullable(r) : r;
    }

    private static Object[] bindable(ParametersParameterAccessor acc) {
        Object[] o = new Object[acc.getParameters().getBindableParameters().getNumberOfParameters()];
        for (int i = 0; i < o.length; i++) {
            o[i] = acc.getBindableValue(i);
        }
        return o;
    }

    private Window<Object> window(
            OliviaDbTemplate tt, OliviaDbQuery q, ScrollPosition pos, long limit, Function<Object, Object> out) {
        OliviaDbPersistentProperty id = root.getIdProperty();
        OliviaDbQuery wq = q;
        long start = 0;
        boolean keyset = pos instanceof KeysetScrollPosition;
        if (pos instanceof KeysetScrollPosition k) {
            if (k.scrollsBackward()) {
                throw new InvalidDataAccessApiUsageException(name + ": DL/I reads forward only");
            }
            if (id == null) {
                throw new InvalidDataAccessApiUsageException(name + ": keyset positions need a key");
            }
            if (!k.isInitial()) {
                Object last = k.getKeys().get(id.getName());
                if (last == null) {
                    throw new InvalidDataAccessApiUsageException(name + ": the keyset position has no " + id.getName());
                }
                wq = wq.after(last);
            }
        } else if (pos instanceof OffsetScrollPosition o) {
            start = o.isInitial() ? 0 : o.getOffset() + 1;
            wq = wq.skip(start);
        }
        if (limit >= 0) {
            wq = wq.limit(limit);
        }
        OliviaDbTemplate.Chunk<?> c = tt.chunk(wq);
        List<?> rows = c.content();
        List<Object> content = rows.stream().map(out).toList();
        long base = start;
        String idName = id == null ? null : id.getName();
        return Window.from(
                content,
                i -> keyset
                        ? ScrollPosition.forward(Map.of(idName, idOf(rows.get(i), idName)))
                        : ScrollPosition.offset(base + i),
                c.hasNext());
    }

    private Object idOf(Object row, String idName) {
        if (row instanceof Map<?, ?> m) {
            return m.get(idName);
        }
        return root.getIdentifierAccessor(row).getIdentifier();
    }

    /** An aggregate as the method returns it; a view row (property values) as the projection. */
    private Object convert(Object row, ResultProcessor processor) {
        if (!(row instanceof Map<?, ?> m)) {
            return processor.processResult(row);
        }
        Class<?> type = processor.getReturnedType().getReturnedType();
        if (type.isInterface()) {
            return pf.createProjection(type, m);
        }
        return dto(type, m);
    }

    private static Object dto(Class<?> type, Map<?, ?> m) {
        try {
            if (type.isRecord()) {
                RecordComponent[] rc = type.getRecordComponents();
                Class<?>[] ts = new Class<?>[rc.length];
                Object[] args = new Object[rc.length];
                for (int i = 0; i < rc.length; i++) {
                    ts[i] = rc[i].getType();
                    args[i] = m.get(rc[i].getName());
                }
                Constructor<?> c = type.getDeclaredConstructor(ts);
                c.setAccessible(true);
                return c.newInstance(args);
            }
            Constructor<?> c = Arrays.stream(type.getDeclaredConstructors())
                    .max((x, y) -> x.getParameterCount() - y.getParameterCount())
                    .orElseThrow();
            String[] names = new DefaultParameterNameDiscoverer().getParameterNames(c);
            if (names == null) {
                throw new InvalidDataAccessApiUsageException(type.getName()
                        + ": constructor parameter names are not known (compile with -parameters or use a record)");
            }
            Object[] args = new Object[names.length];
            for (int i = 0; i < names.length; i++) {
                args[i] = m.get(names[i]);
            }
            c.setAccessible(true);
            return c.newInstance(args);
        } catch (ReflectiveOperationException e) {
            throw new InvalidDataAccessApiUsageException(type.getName() + ": " + e.getMessage(), e);
        }
    }

    @Override
    public String toString() {
        return name + " " + shape();
    }

    /** For callers that print what a method reads (tests, diagnostics). */
    public String plan() {
        return (ssa.isEmpty() ? "scan" : index != null ? "index " + index : "key")
                + (view == null ? "" : " view " + view);
    }
}
