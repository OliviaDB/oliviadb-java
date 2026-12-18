// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.aggregate;

import com.oliviadb.client.dsl.Db;
import com.oliviadb.client.dsl.Page;
import com.oliviadb.spring.client.AggregateTemplate;
import com.oliviadb.spring.client.AsOfInterceptor;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.springframework.data.domain.KeysetScrollPosition;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.OffsetScrollPosition;
import org.springframework.data.domain.ScrollPosition;
import org.springframework.data.domain.Window;
import org.springframework.util.Assert;

/**
 * Maps Spring Data {@link Window} and {@link ScrollPosition} ({@link KeysetScrollPosition} and
 * {@link OffsetScrollPosition}) to OliviaDB listing continuation tokens ({@code after} / {@code
 * next}) and snapshot versions ({@code as_of}).
 *
 * <p>Reference: Spring Data Commons Reference, "Scrolling through Large Query Results"
 * (https://docs.spring.io/spring-data/commons/reference/repositories/scrolling.html).
 */
final class AggregateScrollSupport {
    static final String CURSOR_KEY = "_cursor";
    static final String VERSION_KEY = "_version";

    private AggregateScrollSupport() {}

    static int resolveLimit(Limit limit, int maxPageSize) {
        Assert.notNull(limit, "limit must not be null");
        if (limit.isUnlimited()) {
            return maxPageSize;
        }
        int max = limit.max();
        Assert.isTrue(max >= 1, "scroll limit must be at least 1");
        return Math.min(max, maxPageSize);
    }

    static <M, ID> Window<M> scrollListing(
            AggregateMapping<M, ID> mapping,
            Db.ListReq<M> request,
            ScrollPosition position,
            int pageSize,
            Predicate<M> matchWhile) {
        return scrollListing(mapping, request, position, pageSize, matchWhile, mapping.maxPageSize);
    }

    /** {@code maxPage}: the largest page the listing may be asked for (a child listing's grant depends on its parent). */
    static <M, ID> Window<M> scrollListing(
            AggregateMapping<M, ID> mapping,
            Db.ListReq<M> request,
            ScrollPosition position,
            int pageSize,
            Predicate<M> matchWhile,
            int maxPage) {
        Assert.notNull(position, "scroll position must not be null");
        if (position instanceof OffsetScrollPosition offset) {
            return scrollOffset(mapping, request, offset, pageSize, matchWhile);
        }
        if (!(position instanceof KeysetScrollPosition keyset)) {
            throw new IllegalArgumentException(
                    "unsupported scroll position type: " + position.getClass().getName());
        }
        validateForward(keyset);
        applyKeyset(mapping, request, keyset);
        int fetch = pageSize < maxPage ? pageSize + 1 : pageSize;
        Page<M> page = request.limit(fetch).send();
        List<M> raw = page.nodes();
        List<M> matched = new ArrayList<>(Math.min(raw.size(), pageSize));
        boolean stoppedEarly = false;
        boolean hasMoreMatched = false;
        for (M item : raw) {
            M versioned = mapping.applyVersion(item, page.version());
            if (matchWhile != null && !matchWhile.test(versioned)) {
                stoppedEarly = true;
                break;
            }
            if (matched.size() < pageSize) {
                matched.add(versioned);
            } else {
                hasMoreMatched = true;
                break;
            }
        }
        boolean hasNext = !stoppedEarly && (fetch > pageSize ? hasMoreMatched : page.next() != null);
        String tailCursor = (!stoppedEarly && fetch == pageSize) ? page.next() : null;
        return Window.from(
                List.copyOf(matched),
                index -> keysetPosition(mapping, matched, index, page.version(), tailCursor),
                hasNext);
    }

    static <M, ID> Window<M> scrollWithExactLowerEndpoint(
            AggregateMapping<M, ID> mapping,
            AggregateTemplate<?> template,
            ID lowerKey,
            Db.ListReq<M> request,
            ScrollPosition position,
            int pageSize,
            Predicate<M> matchWhile) {
        Assert.notNull(position, "scroll position must not be null");
        if (position instanceof OffsetScrollPosition offset) {
            long skip = offset.isInitial() ? 0L : offset.getOffset() + 1L;
            var first =
                    request.limit(Math.min(mapping.maxPageSize, pageSize + 1)).send();
            var lower = mapping.findAt(template.db(), lowerKey, first.version());
            Stream<M> rest = mapping.streamFollowing(first);
            Stream<M> combined = Stream.concat(
                    Stream.concat(
                            lower.stream(), first.nodes().stream().map(m -> mapping.applyVersion(m, first.version()))),
                    rest);
            if (matchWhile != null) {
                combined = combined.takeWhile(matchWhile);
            }
            try (Stream<M> stream = combined) {
                Iterator<M> it = stream.skip(skip).iterator();
                List<M> content = new ArrayList<>(pageSize);
                while (content.size() < pageSize && it.hasNext()) {
                    content.add(it.next());
                }
                return Window.from(List.copyOf(content), offset.positionFunction(), it.hasNext());
            }
        }
        if (!(position instanceof KeysetScrollPosition keyset)) {
            throw new IllegalArgumentException(
                    "unsupported scroll position type: " + position.getClass().getName());
        }
        validateForward(keyset);
        if (!keyset.isInitial()) {
            return scrollListing(mapping, request, keyset, pageSize, matchWhile);
        }
        int fetch = pageSize < mapping.maxPageSize ? pageSize + 1 : pageSize;
        Page<M> page = request.limit(fetch).send();
        var lower = mapping.findAt(template.db(), lowerKey, page.version());
        List<M> matched = new ArrayList<>(pageSize);
        boolean stoppedEarly = false;
        boolean hasMoreMatched = false;
        if (lower.isPresent()) {
            M lo = lower.get();
            if (matchWhile == null || matchWhile.test(lo)) {
                matched.add(lo);
            }
        }
        for (M item : page.nodes()) {
            M versioned = mapping.applyVersion(item, page.version());
            if (matchWhile != null && !matchWhile.test(versioned)) {
                stoppedEarly = true;
                break;
            }
            if (matched.size() < pageSize) {
                matched.add(versioned);
            } else {
                hasMoreMatched = true;
                break;
            }
        }
        boolean hasNext =
                !stoppedEarly && (hasMoreMatched || (fetch == pageSize && lower.isEmpty() && page.next() != null));
        String tailCursor = (!stoppedEarly && lower.isEmpty() && fetch == pageSize) ? page.next() : null;
        return Window.from(
                List.copyOf(matched),
                index -> keysetPosition(mapping, matched, index, page.version(), tailCursor),
                hasNext);
    }

    private static <M, ID> Window<M> scrollOffset(
            AggregateMapping<M, ID> mapping,
            Db.ListReq<M> request,
            OffsetScrollPosition offset,
            int pageSize,
            Predicate<M> matchWhile) {
        long skip = offset.isInitial() ? 0L : offset.getOffset() + 1L;
        try (Stream<M> base = mapping.streamVersioned(request)) {
            Stream<M> stream = matchWhile == null ? base : base.takeWhile(matchWhile);
            Iterator<M> it = stream.skip(skip).iterator();
            List<M> content = new ArrayList<>(pageSize);
            while (content.size() < pageSize && it.hasNext()) {
                content.add(it.next());
            }
            return Window.from(List.copyOf(content), offset.positionFunction(), it.hasNext());
        }
    }

    static void validateForward(KeysetScrollPosition keyset) {
        if (keyset.scrollsBackward()) {
            throw new IllegalArgumentException(
                    "aggregate keyset scrolling supports only forward ascending key order, not backward");
        }
    }

    static <M, ID> void applyKeyset(
            AggregateMapping<M, ID> mapping, Db.ListReq<M> request, KeysetScrollPosition keyset) {
        if (keyset.isInitial()) {
            return;
        }
        Map<String, Object> keys = keyset.getKeys();
        Object cursor = keys.get(CURSOR_KEY);
        if (cursor instanceof String token && !token.isEmpty()) {
            request.afterNext(token);
        } else if (keys.containsKey(mapping.keyProperty)) {
            Object idValue = keys.get(mapping.keyProperty);
            Assert.notNull(idValue, "keyset scroll position " + mapping.keyProperty + " must not be null");
            request.after(idValue);
        } else {
            throw new IllegalArgumentException("keyset scroll position must contain '" + mapping.keyProperty
                    + "' or continuation cursor '" + CURSOR_KEY + "'");
        }
        if (AsOfInterceptor.version() == null && keys.get(VERSION_KEY) instanceof Long snapshotVersion) {
            request.asOfIfAllowed(snapshotVersion);
        }
    }

    static <M, ID> KeysetScrollPosition keysetPosition(
            AggregateMapping<M, ID> mapping, List<M> content, int index, long version, String tailCursor) {
        M item = content.get(index);
        ID id = mapping.id.apply(item);
        String cursor = (tailCursor != null && index == content.size() - 1) ? tailCursor : cursorOf(mapping, id);
        Map<String, Object> keys = new LinkedHashMap<>();
        keys.put(mapping.keyProperty, id);
        keys.put(CURSOR_KEY, cursor);
        keys.put(VERSION_KEY, version);
        return ScrollPosition.forward(keys);
    }

    static <M, ID> String cursorOf(AggregateMapping<M, ID> mapping, ID id) {
        String text = mapping.path.apply(id).path().text();
        int slash = text.lastIndexOf('/');
        return slash >= 0 ? text.substring(slash + 1) : text;
    }

    /**
     * Computes a tight UTF-8 upper bound string strictly greater than every string starting with
     * {@code prefix} while keeping the UTF-8 byte length {@code <= prefix}'s byte length (so it
     * stays within the schema's {@code string(N)} bound). Returns {@code null} when no ASCII byte
     * can be incremented (in which case callers rely on client-side {@code startsWith} termination).
     */
    static String utf8PrefixUpperBound(String prefix) {
        byte[] bytes = prefix.getBytes(StandardCharsets.UTF_8);
        for (int i = bytes.length - 1; i >= 0; i--) {
            int unsigned = bytes[i] & 0xFF;
            if (unsigned < 0x7F) {
                byte[] next = Arrays.copyOf(bytes, i + 1);
                next[i] = (byte) (unsigned + 1);
                return new String(next, StandardCharsets.UTF_8);
            }
        }
        return null;
    }
}
