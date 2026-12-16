// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.aggregate;

import com.oliviadb.client.dsl.Db;
import com.oliviadb.spring.client.AggregateTemplate;
import com.oliviadb.spring.client.AsOfInterceptor;
import java.lang.reflect.Method;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.ScrollPosition;
import org.springframework.data.domain.Window;
import org.springframework.data.repository.query.QueryMethod;
import org.springframework.data.repository.query.RepositoryQuery;
import org.springframework.data.repository.query.parser.Part;
import org.springframework.data.repository.query.parser.PartTree;
import org.springframework.util.Assert;
import org.springframework.util.ClassUtils;

/** A derived query is an exact key/index lookup or a server-bounded listing, never a scan filter. */
final class AggregateDerivedQuery<M, ID> implements RepositoryQuery {
    private final Method method;
    private final QueryMethod queryMethod;
    private final AggregateMapping<M, ID> mapping;
    private final AggregateTemplate<?> template;
    private final Part part;
    private final AggregateMapping.Index<M> index;
    private final int top;
    private final boolean multiple;
    private final boolean window;
    private final int scrollPositionIndex;
    private final int limitIndex;
    private final boolean key;
    private final boolean leading;

    AggregateDerivedQuery(
            Method method, QueryMethod queryMethod, AggregateMapping<M, ID> mapping, AggregateTemplate<?> template) {
        this.method = method;
        this.queryMethod = queryMethod;
        this.mapping = mapping;
        this.template = template;

        PartTree tree = new PartTree(method.getName(), mapping.modelType);
        List<Part> parts = tree.getParts().stream().toList();
        if (parts.size() > 1
                || tree.isCountProjection()
                || tree.isExistsProjection()
                || tree.isDelete()
                || tree.isDistinct()
                || tree.getSort().isSorted()) {
            throw unsupported("expected one key or indexed predicate (no compound filters or sort)");
        }

        Class<?> result = method.getReturnType();
        window = result == Window.class;
        multiple = result == List.class || result == Collection.class || result == Iterable.class;

        Class<?>[] paramTypes = method.getParameterTypes();
        int predicateArgs = parts.isEmpty() ? 0 : parts.get(0).getNumberOfArguments();
        int scrollIdx = -1;
        int limIdx = -1;
        for (int i = predicateArgs; i < paramTypes.length; i++) {
            Class<?> pt = paramTypes[i];
            if (ScrollPosition.class.isAssignableFrom(pt) && scrollIdx < 0) {
                scrollIdx = i;
            } else if (Limit.class.isAssignableFrom(pt) && limIdx < 0) {
                limIdx = i;
            } else {
                throw unsupported("unexpected parameter " + pt.getName() + " at position " + i);
            }
        }
        scrollPositionIndex = scrollIdx;
        limitIndex = limIdx;

        if (parts.isEmpty()) {
            if (!window || scrollPositionIndex < 0) {
                throw unsupported("expected one key or indexed predicate (no compound filters or sort)");
            }
            part = null;
            key = false;
            leading = false;
            index = null;
        } else {
            part = parts.get(0);
            if (part.shouldIgnoreCase() != Part.IgnoreCaseType.NEVER || paramTypes.length < predicateArgs) {
                throw unsupported("expected only the predicate arguments, without case folding");
            }
            String property = part.getProperty().toDotPath();
            key = mapping.keyProperty.equals(property);
            leading = property.equals(mapping.leadingKeyPart);
            index = mapping.indexes.get(property);
        }

        boolean single = false;
        if (part != null) {
            switch (part.getType()) {
                case SIMPLE_PROPERTY -> {
                    if (!key && !leading && index == null) {
                        throw unsupported("missing index binding for "
                                + part.getProperty().toDotPath());
                    }
                    if (window && !leading) {
                        throw unsupported("Window scrolling over SIMPLE_PROPERTY requires a leading key part");
                    }
                    single = key || (index != null && index.unique());
                }
                case STARTING_WITH -> {
                    if (!key || mapping.idType != String.class || mapping.keyOrder == null) {
                        throw unsupported("missing String key range binding for "
                                + part.getProperty().toDotPath() + " (configure withKeyRanges)");
                    }
                    single = false;
                }
                case BETWEEN, GREATER_THAN, LESS_THAN_EQUAL -> {
                    if (!key || mapping.keyOrder == null) {
                        throw unsupported("missing scalar key range binding for "
                                + part.getProperty().toDotPath());
                    }
                    single = false;
                }
                default -> throw unsupported("no server key or index operation for " + part.getType());
            }

            Class<?> expected = key ? mapping.idType : index != null ? index.valueType() : null;
            if (expected != null) {
                for (int i = 0; i < predicateArgs; i++) {
                    Class<?> argType = paramTypes[i];
                    if (!ClassUtils.resolvePrimitiveIfNecessary(expected)
                            .isAssignableFrom(ClassUtils.resolvePrimitiveIfNecessary(argType))) {
                        throw unsupported("predicate arguments must be " + expected.getName());
                    }
                }
            }
        }

        if (!queryMethod.getReturnedObjectType().equals(mapping.modelType)) {
            throw unsupported("projections are not supported; return the aggregate root");
        }

        top = tree.getMaxResults() == null ? Integer.MAX_VALUE : tree.getMaxResults();
        if (top < 1) {
            throw unsupported("Top/First must be positive");
        }
        if (window) {
            if (scrollPositionIndex < 0) {
                throw unsupported("Window queries require a ScrollPosition parameter");
            }
        } else if (scrollPositionIndex >= 0) {
            throw unsupported("ScrollPosition parameter requires a Window return type");
        } else if (!multiple && ((result != mapping.modelType && result != Optional.class) || (!single && top != 1))) {
            throw unsupported("return List, Window, or a root/Optional for a single result");
        }
    }

    private IllegalArgumentException unsupported(String reason) {
        return new IllegalArgumentException("aggregate query " + method.toGenericString() + ": " + reason
                + "; queries that need an unbounded filter are not supported");
    }

    @Override
    public Object execute(Object[] args) {
        for (Object value : args) {
            Assert.notNull(value, "aggregate query arguments must not be null");
        }
        if (window) {
            return executeWindow(args);
        }
        int maxResults = effectiveLimit(args);
        List<M> results = switch (part.getType()) {
            case SIMPLE_PROPERTY -> equalTo(args[0], maxResults);
            case STARTING_WITH -> startingWith((String) args[0], maxResults);
            case GREATER_THAN -> collect(listing(maxResults).after(args[0]), maxResults);
            case LESS_THAN_EQUAL -> collect(listing(maxResults).to(args[0]), maxResults);
            case BETWEEN -> between(mapping.idType.cast(args[0]), mapping.idType.cast(args[1]), maxResults);
            default -> throw unsupported("query was not validated");
        };
        return multiple ? results : results.stream().findFirst().orElse(null);
    }

    private int effectiveLimit(Object[] args) {
        int lim = top;
        if (limitIndex >= 0) {
            Limit l = (Limit) args[limitIndex];
            if (l.isLimited()) {
                Assert.isTrue(l.max() >= 1, "limit must be at least 1");
                lim = Math.min(lim, l.max());
            }
        }
        return lim;
    }

    private Window<M> executeWindow(Object[] args) {
        ScrollPosition position = (ScrollPosition) args[scrollPositionIndex];
        int pageSize = limitIndex >= 0
                ? AggregateScrollSupport.resolveLimit((Limit) args[limitIndex], mapping.maxPageSize)
                : Math.min(top == Integer.MAX_VALUE ? mapping.maxPageSize : top, mapping.maxPageSize);
        if (top != Integer.MAX_VALUE) {
            pageSize = Math.min(pageSize, top);
        }
        if (part == null) {
            return AggregateScrollSupport.scrollListing(
                    mapping, mapping.list.apply(template), position, pageSize, null);
        }
        return switch (part.getType()) {
            case SIMPLE_PROPERTY ->
                AggregateScrollSupport.scrollListing(
                        mapping, mapping.list.apply(template).prefix(args[0]), position, pageSize, null);
            case STARTING_WITH -> scrollStartingWith((String) args[0], position, pageSize);
            case GREATER_THAN ->
                AggregateScrollSupport.scrollListing(
                        mapping, mapping.list.apply(template).after(args[0]), position, pageSize, null);
            case LESS_THAN_EQUAL ->
                AggregateScrollSupport.scrollListing(
                        mapping, mapping.list.apply(template).to(args[0]), position, pageSize, null);
            case BETWEEN ->
                scrollBetween(mapping.idType.cast(args[0]), mapping.idType.cast(args[1]), position, pageSize);
            default -> throw unsupported("query was not validated");
        };
    }

    private Window<M> scrollStartingWith(String prefix, ScrollPosition position, int pageSize) {
        if (prefix.isEmpty()) {
            return AggregateScrollSupport.scrollListing(
                    mapping, mapping.list.apply(template), position, pageSize, null);
        }
        Db.ListReq<M> req = mapping.list.apply(template).after(prefix);
        String upper = AggregateScrollSupport.utf8PrefixUpperBound(prefix);
        if (upper != null) {
            req.to(upper);
        }
        Predicate<M> matches = m -> ((String) mapping.id.apply(m)).startsWith(prefix);
        return AggregateScrollSupport.scrollWithExactLowerEndpoint(
                mapping, template, mapping.idType.cast(prefix), req, position, pageSize, matches);
    }

    private Window<M> scrollBetween(ID from, ID to, ScrollPosition position, int pageSize) {
        if (mapping.keyOrder.compare(from, to) > 0) {
            return Window.from(List.of(), index -> position, false);
        }
        Db.ListReq<M> req = mapping.list.apply(template).after(from).to(to);
        return AggregateScrollSupport.scrollWithExactLowerEndpoint(
                mapping, template, from, req, position, pageSize, null);
    }

    private List<M> equalTo(Object value, int maxResults) {
        if (key) {
            return mapping.find
                    .apply(template, mapping.idType.cast(value))
                    .map(List::of)
                    .orElseGet(List::of);
        }
        if (leading) {
            return collect(listing(maxResults).prefix(value), maxResults);
        }
        if (AsOfInterceptor.version() != null) {
            throw unsupported("index lookups do not take a version");
        }
        return index.lookup().apply(template.db(), value).stream()
                .limit(maxResults)
                .toList();
    }

    private List<M> startingWith(String prefix, int maxResults) {
        if (prefix.isEmpty()) {
            return collect(listing(maxResults), maxResults);
        }
        String upper = AggregateScrollSupport.utf8PrefixUpperBound(prefix);
        Db.ListReq<M> req = listing(maxResults).after(prefix);
        if (upper != null) {
            req.to(upper);
        }
        var first = req.send();
        var exact = mapping.findAt(template.db(), mapping.idType.cast(prefix), first.version());
        Stream<M> rest = first.next() == null
                ? Stream.empty()
                : streamRemainder(first.next(), upper, first.version(), maxResults);
        Stream<M> firstNodes = first.nodes().stream().map(m -> mapping.applyVersion(m, first.version()));
        try (Stream<M> roots = Stream.concat(Stream.concat(exact.stream(), firstNodes), rest)) {
            return roots.takeWhile(m -> ((String) mapping.id.apply(m)).startsWith(prefix))
                    .limit(maxResults)
                    .toList();
        }
    }

    private Stream<M> streamRemainder(String nextCursor, String upper, long version, int maxResults) {
        Db.ListReq<M> cont = listing(maxResults).afterNext(nextCursor).asOfIfAllowed(version);
        if (upper != null) {
            cont.to(upper);
        }
        return mapping.streamVersioned(cont);
    }

    private Db.ListReq<M> listing(int maxResults) {
        return mapping.list.apply(template).limit(Math.min(maxResults, mapping.maxPageSize));
    }

    private List<M> collect(Db.ListReq<M> request, int maxResults) {
        try (Stream<M> roots = mapping.streamVersioned(request)) {
            return roots.limit(maxResults).toList();
        }
    }

    private List<M> between(ID from, ID to, int maxResults) {
        if (mapping.keyOrder.compare(from, to) > 0) {
            return List.of();
        }
        // The wire lower bound is exclusive. Read the lower endpoint at the listing's
        // snapshot so BETWEEN is inclusive, even when the lower key is absent.
        var first = listing(maxResults).after(from).to(to).send();
        var lower = mapping.findAt(template.db(), from, first.version());
        Stream<M> rest = first.next() == null
                ? Stream.empty()
                : mapping.streamVersioned(
                        listing(maxResults).afterNext(first.next()).to(to).asOfIfAllowed(first.version()));
        Stream<M> firstNodes = first.nodes().stream().map(m -> mapping.applyVersion(m, first.version()));
        try (Stream<M> roots = Stream.concat(Stream.concat(lower.stream(), firstNodes), rest)) {
            return roots.limit(maxResults).toList();
        }
    }

    @Override
    public QueryMethod getQueryMethod() {
        return queryMethod;
    }
}
