// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.aggregate;

import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.ScrollPosition;
import org.springframework.data.domain.Window;
import org.springframework.data.repository.NoRepositoryBean;
import org.springframework.data.repository.Repository;

/**
 * Spring Data repository for a child type of a generated aggregate (an account under a customer,
 * a posting under an account). The id is a composite that holds the parent's id and the child's
 * own key; a child is read by that id or listed under its parent, always in ascending key order.
 * The mapping ({@link AggregateMapping#child}) decides what the profile lets it do: a write the
 * profile does not grant is an {@link UnsupportedOperationException} that names the grant.
 *
 * <p>Not here, and open: the newest N children (a descending listing needs the server's, #324),
 * derived query methods and index lookups of children, and counts over a parent.
 *
 * @param <M> the child type
 * @param <ID> its composite id
 * @param <P> the parent's id
 */
@NoRepositoryBean
public interface ChildRepository<M, ID, P> extends Repository<M, ID> {
    Optional<M> findById(ID id);

    boolean existsById(ID id);

    /**
     * Inserts a new child (one with no stored state signal is new); an existing key is a {@code
     * DuplicateKeyException}, and a stored one with a version is written as an update, which the
     * mapping may refuse.
     */
    <S extends M> S save(S entity);

    <S extends M> List<S> saveAll(Iterable<S> entities);

    void deleteById(ID id);

    void delete(M entity);

    /** Every child of the parent, in ascending key order, read page by page to the end. */
    List<M> findAllByParent(P parent);

    /** A lazy listing of the parent's children; close the stream. */
    Stream<M> streamByParent(P parent);

    /**
     * Scrolling under the parent: a {@code KeysetScrollPosition} (forward) or an {@code
     * OffsetScrollPosition}; the page is at most the profile's limit for this listing.
     */
    Window<M> findAllByParent(P parent, ScrollPosition position, Limit limit);
}
