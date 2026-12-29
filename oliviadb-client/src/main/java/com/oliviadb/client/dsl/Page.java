// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * One page of a listing.
 *
 * <p>{@link #following()} (or {@code db.next(page)}) reads the page after this one: the same
 * listing, after {@code next}, at this page's version, so the pages are one snapshot (the
 * profile must allow {@code as_of}).
 *
 * @param <T> the model
 * @param nodes the nodes
 * @param next give it to {@code afterNext} for the next page; null after the last
 * @param version the version read
 * @param more reads the following page; null for a page that was not read by a listing
 * @param oneState whether everything the listing read up to and including this page came from one state: false
 *     once a page was read without the version of the first (OliviaDB/oliviadb#324)
 */
public record Page<T>(List<T> nodes, String next, long version, Supplier<Page<T>> more, boolean oneState) {
    /** Creates a single-state page with no automatic next-page loader ({@code more = null}). */
    public Page(List<T> nodes, String next, long version) {
        this(nodes, next, version, null, true);
    }

    /** Creates a single-state page with next-page loader {@code more}. */
    public Page(List<T> nodes, String next, long version, Supplier<Page<T>> more) {
        this(nodes, next, version, more, true);
    }

    /** The continuation as a value for {@code after(Cursor)}; empty after the last page. */
    public Optional<Cursor> cursor() {
        return Optional.ofNullable(next).map(Cursor::new);
    }

    /**
     * The page after this one; empty after the last. A page built by hand (not read by a listing)
     * cannot continue: {@link IllegalStateException}.
     */
    public Optional<Page<T>> following() {
        if (next == null) {
            return Optional.empty();
        }
        if (more == null) {
            throw new IllegalStateException("this page was not read by a listing: use afterNext(" + next + ")");
        }
        return Optional.of(more.get());
    }

    /** Pages are equal when their nodes, cursor and version are (the continuation is not compared). */
    @Override
    public boolean equals(Object o) {
        return o instanceof Page<?> p
                && nodes.equals(p.nodes)
                && java.util.Objects.equals(next, p.next)
                && version == p.version;
    }

    @Override
    public int hashCode() {
        return java.util.Objects.hash(nodes, next, version);
    }
}
