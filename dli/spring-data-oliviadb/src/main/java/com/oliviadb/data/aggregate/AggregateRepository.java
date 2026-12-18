// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.aggregate;

import com.oliviadb.client.dsl.Page;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.ScrollPosition;
import org.springframework.data.domain.Slice;
import org.springframework.data.domain.Window;
import org.springframework.data.repository.ListCrudRepository;
import org.springframework.data.repository.ListPagingAndSortingRepository;
import org.springframework.data.repository.NoRepositoryBean;

/** Spring Data repository for roots of a generated aggregate; child writes use the typed template. */
@NoRepositoryBean
public interface AggregateRepository<M, ID> extends ListCrudRepository<M, ID>, ListPagingAndSortingRepository<M, ID> {
    /**
     * Writes the root over a stored node of the same key, or inserts it when there is none (the
     * transaction's {@code put}: the fields the model carries are set, children are not replaced).
     * {@code save} does this only for an entity that is not new; for one that carries no signal of
     * being new or stored (a generated record has no version component), {@code save} inserts and
     * refuses an existing key, and this is the call that overwrites it (OliviaDB/oliviadb#250). A
     * {@code @Version} that is set is still sent as the write's condition.
     */
    <S extends M> S upsert(S entity);

    /** {@link #upsert} for several roots in one transaction. */
    <S extends M> java.util.List<S> upsertAll(Iterable<S> entities);

    /**
     * The root read with what {@code fetch} asks for: {@link Fetch#tree()} brings its subtree in
     * one trip (the mapping needs {@code withTree}; the generated one has it where the profile
     * grants the tree read), {@link Fetch#root()} is {@code findById}.
     */
    java.util.Optional<M> findById(ID id, Fetch fetch);

    /** Offset paging without computing a total. Use cursors rather than large offsets. */
    Slice<M> findSlice(Pageable pageable);

    /**
     * Spring Data scrolling mapped to OliviaDB listing continuation tokens ({@code KeysetScrollPosition})
     * or offset traversal ({@code OffsetScrollPosition}), in ascending key order.
     */
    Window<M> findAll(ScrollPosition position, Limit limit);

    /**
     * Server cursor paging in ascending key order. Pass null for the first page.
     *
     * @deprecated returns the SDK's own {@code Page} beside Spring Data's {@code Page} of {@code
     *     findAll(Pageable)}; use {@link #findAll(ScrollPosition, Limit)}, which continues at the
     *     first page's snapshot and returns Spring Data's {@code Window}
     *     (OliviaDB/oliviadb#359, java 18)
     */
    @Deprecated(since = "0.6.0")
    Page<M> findAllAfter(@Nullable String cursor, int limit);

    /**
     * Continue at the first page's version (requires the profile's as-of grant).
     *
     * @deprecated see {@link #findAllAfter(String, int)}
     */
    @Deprecated(since = "0.6.0")
    Page<M> findAllAfter(@Nullable String cursor, int limit, long version);

    /** A lazy sequential listing. Continuation pages use the first page's snapshot. */
    Stream<M> streamAll();
}
