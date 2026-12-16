// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import static org.assertj.core.api.Assertions.assertThat;

import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.dsl.Db;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * OliviaDB/oliviadb#317: the {@code Db} bean is the class of {@code oliviadb.client.db-class}, so a
 * generated subclass (with {@code watch} on a native one) can be injected, also into a bean that is
 * created before it.
 */
class DbBeanTypeTest {
    /** Stands for a generated {@code BankDb}. */
    public static class BankDb extends Db {
        public BankDb(OliviaDbClient client) {
            super(client);
        }
    }

    /** A consumer that asks for the subclass. */
    static final class Service {
        final BankDb db;

        Service(BankDb db) {
            this.db = db;
        }
    }

    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withPropertyValues(
                    "oliviadb.client.url=http://127.0.0.1:1",
                    "oliviadb.client.api-key=k",
                    "oliviadb.client.schema-check=off",
                    "oliviadb.client.db-class=" + BankDb.class.getName())
            .withBean(org.springframework.boot.health.autoconfigure.actuate.endpoint.HealthEndpointProperties.class)
            .withConfiguration(AutoConfigurations.of(OliviaDbClientAutoConfiguration.class));

    @Test
    void theGeneratedClassCanBeInjectedIntoABeanCreatedBeforeIt() {
        context.withInitializer(ctx -> ((org.springframework.context.support.GenericApplicationContext) ctx)
                        .registerBean("early", Service.class))
                .run(app -> {
                    assertThat(app).hasNotFailed();
                    assertThat(app.getBean(BankDb.class)).isSameAs(app.getBean(Db.class));
                    assertThat(app.getBean("early", Service.class).db).isInstanceOf(BankDb.class);
                });
    }
}
