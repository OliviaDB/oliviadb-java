// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import com.oliviadb.client.dsl.CanGet;
import com.oliviadb.client.dsl.CanInsert;
import com.oliviadb.client.dsl.CanList;
import com.oliviadb.client.dsl.CanTree;
import com.oliviadb.client.dsl.CollPath;
import com.oliviadb.client.dsl.NodePath;
import com.oliviadb.client.dsl.Page;
import java.util.Optional;
import java.util.function.Function;

/**
 * A template-based repository of one aggregate of the schema, on the generated code's paths (not the Spring Data one, {@code com.oliviadb.data.aggregate.AggregateRepository}; this class was
 * {@code com.oliviadb.spring.client.AggregateRepository} up to 0.5, OliviaDB/oliviadb#260): extend it for each
 * aggregate the application uses and add the updates its profile grants with {@link #template}
 * and {@link #path}. Its operations join the thread's transaction and read at the call's {@link
 * AsOf} version, as {@link AggregateTemplate}'s do.
 *
 * <pre>{@code
 * @Repository
 * class Shelves extends AggregateTemplateRepository<Shelf, Shelf.New, String, ShelfPath, ShelfColl> {
 *     Shelves(AggregateTemplate<?> t) { super(t, Shelf::key, Shelf.all()); }
 *     void relabel(String id, String label) { template.update(path(id), p -> p.setLabel(label)); }
 * }
 * }</pre>
 *
 * @param <M> the aggregate's root model
 * @param <N> the new-root type
 * @param <K> the key ({@code String} for one key part; a record of yours for several)
 * @param <P> the root's path type
 * @param <C> the aggregate's collection path type
 */
public abstract class AggregateTemplateRepository<
        M, N, K, P extends CanGet & CanTree & NodePath<M>, C extends CanList & CanInsert & CollPath<M, N>> {
    protected final AggregateTemplate<?> template;
    private final Function<K, P> key;
    private final C all;

    protected AggregateTemplateRepository(AggregateTemplate<?> template, Function<K, P> key, C all) {
        this.template = template;
        this.key = key;
        this.all = all;
    }

    /** The root's path for a key. */
    protected P path(K id) {
        return key.apply(id);
    }

    /** The root, or empty. */
    public Optional<M> findById(K id) {
        return template.find(path(id));
    }

    /** The whole aggregate: the root with its subtree. */
    public M aggregate(K id) {
        return template.tree(path(id));
    }

    /** Returns {@code true} if an aggregate with key {@code id} exists. */
    public boolean existsById(K id) {
        return findById(id).isPresent();
    }

    /** The first page of roots in key order. */
    public Page<M> findAll(int limit) {
        return template.list(all, limit);
    }

    /** The page after a page's {@code next} cursor. */
    public Page<M> findAll(String next, int limit) {
        return template.listAfter(all, next, limit);
    }

    /** Insert a new root (with the transaction, if any). */
    public void insert(N root) {
        template.insert(all, root);
    }
}
