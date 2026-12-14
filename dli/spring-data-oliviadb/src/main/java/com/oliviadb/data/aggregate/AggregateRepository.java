// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.aggregate;

import com.oliviadb.client.dsl.Page;
import java.util.stream.Stream;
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
    /** Offset paging without computing a total. Use cursors rather than large offsets. */
    Slice<M> findSlice(Pageable pageable);

    /**
     * Spring Data scrolling mapped to OliviaDB listing continuation tokens ({@code KeysetScrollPosition})
     * or offset traversal ({@code OffsetScrollPosition}), in ascending key order.
     */
    Window<M> findAll(ScrollPosition position, Limit limit);

    /** Server cursor paging in ascending key order. Pass null for the first page. */
    Page<M> findAllAfter(String cursor, int limit);

    /** Continue at the first page's version (requires the profile's as-of grant). */
    Page<M> findAllAfter(String cursor, int limit, long version);

    /** A lazy sequential listing. Continuation pages use the first page's snapshot. */
    Stream<M> streamAll();
}
