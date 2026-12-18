// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.mock.env.MockEnvironment;

/** Which of the two managers is primary (OliviaDB/oliviadb#260). */
class PrimaryTransactionManagerTest {
    private static DefaultListableBeanFactory beans(boolean dli, boolean aggregate) {
        var f = new DefaultListableBeanFactory();
        if (dli) {
            var d = new RootBeanDefinition(Object.class);
            d.setPrimary(true); // as the DL/I auto-configuration's @Primary
            f.registerBeanDefinition(PrimaryTransactionManager.DLI, d);
        }
        if (aggregate) {
            f.registerBeanDefinition(PrimaryTransactionManager.AGGREGATE, new RootBeanDefinition(Object.class));
        }
        return f;
    }

    private static void run(DefaultListableBeanFactory f, String choice) {
        var p = new PrimaryTransactionManager();
        var env = new MockEnvironment();
        if (choice != null) {
            env.setProperty(PrimaryTransactionManager.PROPERTY, choice);
        }
        p.setEnvironment(env);
        p.postProcessBeanFactory(f);
    }

    @Test
    void theAggregateManagerIsPrimaryWithTheDliOne() {
        var f = beans(true, true);
        run(f, null);
        assertTrue(f.getBeanDefinition(PrimaryTransactionManager.AGGREGATE).isPrimary());
        assertFalse(f.getBeanDefinition(PrimaryTransactionManager.DLI).isPrimary());
    }

    @Test
    void thePropertyKeepsTheDliManagerPrimary() {
        var f = beans(true, true);
        run(f, "dli");
        assertTrue(f.getBeanDefinition(PrimaryTransactionManager.DLI).isPrimary());
        assertFalse(f.getBeanDefinition(PrimaryTransactionManager.AGGREGATE).isPrimary());
    }

    @Test
    void aLoneManagerIsLeftAlone() {
        var f = beans(true, false);
        run(f, null);
        assertTrue(f.getBeanDefinition(PrimaryTransactionManager.DLI).isPrimary());
    }

    @Test
    void anUnknownChoiceIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> run(beans(true, true), "both"));
    }
}
