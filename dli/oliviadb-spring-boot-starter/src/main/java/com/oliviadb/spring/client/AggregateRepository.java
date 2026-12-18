// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import com.oliviadb.client.dsl.CanGet;
import com.oliviadb.client.dsl.CanInsert;
import com.oliviadb.client.dsl.CanList;
import com.oliviadb.client.dsl.CanTree;
import com.oliviadb.client.dsl.CollPath;
import com.oliviadb.client.dsl.NodePath;
import java.util.function.Function;

/**
 * The 0.5 name of {@link AggregateTemplateRepository}.
 *
 * @deprecated renamed {@link AggregateTemplateRepository}, so that it is not mistaken for the Spring
 *     Data {@code com.oliviadb.data.aggregate.AggregateRepository}; this class is removed in 0.7
 *     (OliviaDB/oliviadb#260). Only the {@code extends} clause changes.
 */
@Deprecated(since = "0.6.0", forRemoval = true)
public abstract class AggregateRepository<
                M, N, K, P extends CanGet & CanTree & NodePath<M>, C extends CanList & CanInsert & CollPath<M, N>>
        extends AggregateTemplateRepository<M, N, K, P, C> {
    protected AggregateRepository(AggregateTemplate<?> template, Function<K, P> key, C all) {
        super(template, key, all);
    }
}
