// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.repository;

import java.util.stream.Stream;
import org.springframework.data.repository.ListCrudRepository;
import org.springframework.data.repository.ListPagingAndSortingRepository;
import org.springframework.data.repository.NoRepositoryBean;

/**
 * A repository of aggregates: a root segment type {@code T} with key {@code ID} and its
 * {@code @Child} collections. {@code findById} is one qualified GU; {@code findAll},
 * {@code count} and {@code streamAll} read every root (a scan); {@code save} writes what
 * changed; {@code delete} is a DLET of the root (its dependents go with it). Sorting is the
 * database's own: unsorted or by the key ascending.
 */
@NoRepositoryBean
public interface OliviaDbRepository<T, ID> extends ListCrudRepository<T, ID>, ListPagingAndSortingRepository<T, ID> {
    /** Insert a new aggregate (ISRT of every segment); an existing key is a {@code DuplicateKeyException}. */
    <S extends T> S insert(S aggregate);

    /**
     * Every root, read as the stream is consumed. Inside a transaction it uses the
     * transaction's program; outside one the stream has a program of its own until it is
     * closed (or read to the end): use it in try-with-resources.
     */
    Stream<T> streamAll();
}
