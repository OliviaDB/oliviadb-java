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

    /**
     * OliviaDB/oliviadb#1080: the two forms of the template that inject, with {@code db-class} set.
     * The template bean is declared as {@code AggregateTemplate<Db>}.
     */
    static final class Templates {
        final AggregateTemplate<Db> base;
        final AggregateTemplate<?> any;

        Templates(AggregateTemplate<Db> base, AggregateTemplate<?> any) {
            this.base = base;
            this.any = any;
        }
    }

    /** The form the Javadoc showed before: no bean has this type. */
    static final class OfTheGeneratedClass {
        OfTheGeneratedClass(AggregateTemplate<BankDb> template) {}
    }

    /** A template of a class that is not the configured one. */
    static final class OfAnotherClass {
        OfAnotherClass(AggregateTemplate<OtherDb> template) {}
    }

    public static class OtherDb extends Db {
        public OtherDb(OliviaDbClient client) {
            super(client);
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

    @Test
    void theTemplateInjectsAsOfDbAndAsOfAnyDb() {
        context.withInitializer(ctx -> ((org.springframework.context.support.GenericApplicationContext) ctx)
                        .registerBean("early", Templates.class))
                .run(app -> {
                    assertThat(app).hasNotFailed();
                    Templates t = app.getBean("early", Templates.class);
                    assertThat(t.base).isSameAs(t.any);
                });
    }

    @Test
    void aTemplateTypedByTheGeneratedClassIsRefusedAtStartup() {
        context.withInitializer(ctx -> ((org.springframework.context.support.GenericApplicationContext) ctx)
                        .registerBean("early", OfTheGeneratedClass.class))
                .run(app -> assertThat(app).hasFailed());
    }

    @Test
    void aTemplateOfAnotherClassIsRefusedAtStartup() {
        context.withInitializer(ctx -> ((org.springframework.context.support.GenericApplicationContext) ctx)
                        .registerBean("early", OfAnotherClass.class))
                .run(app -> assertThat(app).hasFailed());
    }
}
