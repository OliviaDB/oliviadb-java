// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.aggregate.genpkg;

import com.oliviadb.data.aggregate.AggregateMapping;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Stands for a generated {@code <Schema>Repositories}: one mapping bean. */
@Configuration(proxyBeanMethods = false)
public class ShopRepositories {
    @Bean
    @SuppressWarnings("rawtypes")
    public AggregateMapping shelfMapping() {
        return null;
    }
}
