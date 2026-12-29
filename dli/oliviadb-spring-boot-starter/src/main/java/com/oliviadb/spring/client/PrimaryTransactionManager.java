// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import org.springframework.beans.BeansException;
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
 * two in the context nothing changes (OliviaDB/oliviadb#260). With the model on ({@code oliviadb.model.schema}) its
 * {@code modelTransactionManager} is the default; {@code model}, {@code aggregate} or {@code dli} choose.
 */
final class PrimaryTransactionManager implements BeanFactoryPostProcessor, EnvironmentAware {
    static final String PROPERTY = "oliviadb.client.primary-transaction-manager";
    static final String DLI = "transactionManager";
    static final String AGGREGATE = "aggregateTransactionManager";
    static final String MODEL = "modelTransactionManager";

    private Environment environment;

    @Override
    public void setEnvironment(Environment environment) {
        this.environment = environment;
    }

    @Override
    public void postProcessBeanFactory(ConfigurableListableBeanFactory beans) throws BeansException {
        java.util.List<String> present = java.util.stream.Stream.of(DLI, AGGREGATE, MODEL)
                .filter(beans::containsBeanDefinition)
                .toList();
        if (present.size() < 2) {
            return;
        }
        String choice = environment
                .getProperty(PROPERTY, present.contains(MODEL) ? "model" : "aggregate")
                .trim()
                .toLowerCase(java.util.Locale.ROOT);
        String chosen = switch (choice) {
            case "aggregate" -> AGGREGATE;
            case "dli" -> DLI;
            case "model" -> MODEL;
            default ->
                throw new IllegalArgumentException(
                        PROPERTY + " is '" + choice + "': it must be aggregate, dli or model");
        };
        if (!present.contains(chosen)) {
            throw new IllegalArgumentException(PROPERTY + " is '" + choice + "': there is no such manager here");
        }
        present.forEach(n -> beans.getBeanDefinition(n).setPrimary(n.equals(chosen)));
    }
}
