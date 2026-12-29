// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.repository;

import java.util.List;
import java.util.Optional;

/**
 * Operations on one segment type T with key K. Roots: by key; dependents: under the keys
 * of their parents from the root down ({@code parentKeys}). Each method is one or a few DL/I
 * calls: findById a qualified GU, findAll and count a GU/GN loop over the segment type (a
 * scan), save a GHU then REPL or ISRT, deleteById a GHU and DLET.
 */
public interface DliCrudRepository<T extends Record, K> {
    /** Reads a root segment by key via a qualified {@code GU}, returning empty on {@code GE}. */
    Optional<T> findById(K key);

    /** Returns {@code true} if a root segment exists for {@code key}. */
    boolean existsById(K key);

    /** Scans and returns all root segments of type {@code T} in database order. */
    List<T> findAll();

    /** Scans and returns the total number of root segments of type {@code T}. */
    long count();

    /** A root: replaced when its key exists (bytes it does not map are kept), else inserted. */
    T save(T record);

    /** A root and its dependents; nothing when the key does not exist. */
    void deleteById(K key);

    /** Segments of a type under the parent path given by keys from the root down. */
    <C extends Record> List<C> findChildren(List<?> parentKeys, Class<C> type);

    /** Insert a dependent under the parent path given by keys from the root down. */
    <C extends Record> C insertChild(List<?> parentKeys, C child);
}
