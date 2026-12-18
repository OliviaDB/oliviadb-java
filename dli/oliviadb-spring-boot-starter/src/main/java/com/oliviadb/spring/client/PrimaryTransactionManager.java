// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import org.springframework.beans.BeansException;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.context.EnvironmentAware;
import org.springframework.core.env.Environment;

/**
 * Chooses which transaction manager an unqualified {@code @Transactional} gets when the DL/I
 * manager ({@code transactionManager}) and the typed client's {@code aggregateTransactionManager}
 * are both in the context: the aggregate one by default, since a typed client is the way new
 * applications reach the data and its writes are refused inside another manager's transaction;
 * {@code oliviadb.client.primary-transaction-manager=dli} keeps the 0.5 behaviour. With one of the
 * two in the context nothing changes (OliviaDB/oliviadb#260).
 */
final class PrimaryTransactionManager implements BeanFactoryPostProcessor, EnvironmentAware {
    static final String PROPERTY = "oliviadb.client.primary-transaction-manager";
    static final String DLI = "transactionManager";
    static final String AGGREGATE = "aggregateTransactionManager";

    private Environment environment;

    @Override
    public void setEnvironment(Environment environment) {
        this.environment = environment;
    }

    @Override
    public void postProcessBeanFactory(ConfigurableListableBeanFactory beans) throws BeansException {
        if (!beans.containsBeanDefinition(DLI) || !beans.containsBeanDefinition(AGGREGATE)) {
            return;
        }
        String choice = environment.getProperty(PROPERTY, "aggregate");
        boolean aggregate;
        switch (choice.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "aggregate" -> aggregate = true;
            case "dli" -> aggregate = false;
            default ->
                throw new IllegalArgumentException(PROPERTY + " is '" + choice + "': it must be aggregate or dli");
        }
        BeanDefinition dli = beans.getBeanDefinition(DLI);
        BeanDefinition agg = beans.getBeanDefinition(AGGREGATE);
        dli.setPrimary(!aggregate);
        agg.setPrimary(aggregate);
    }
}
