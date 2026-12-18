// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.aggregate;

import static org.assertj.core.api.Assertions.assertThat;

import com.oliviadb.data.aggregate.genpkg.GenDb;
import com.oliviadb.data.aggregate.genpkg.ShopRepositories;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Import;

/**
 * OliviaDB/oliviadb#260, #327: the generated {@code <Schema>Repositories} configuration next to the
 * {@code db-class} is registered without an {@code @Import}, once.
 */
class GeneratedMappingsRegistrarTest {
    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AggregateMappingsAutoConfiguration.class));

    @Test
    void theConfigurationNextToTheDbClassIsRegistered() {
        context.withPropertyValues("oliviadb.client.db-class=" + GenDb.class.getName())
                .run(app -> {
                    assertThat(app).hasNotFailed();
                    assertThat(app).hasSingleBean(ShopRepositories.class);
                    assertThat(app.containsBean("shelfMapping")).isTrue();
                });
    }

    @Test
    void anImportedConfigurationIsNotRegisteredTwice() {
        context.withPropertyValues("oliviadb.client.db-class=" + GenDb.class.getName())
                .withUserConfiguration(Imported.class)
                .run(app -> {
                    assertThat(app).hasNotFailed();
                    assertThat(app.getBeansOfType(ShopRepositories.class)).hasSize(1);
                });
    }

    @Test
    void offAndNoDbClassRegisterNothing() {
        context.withPropertyValues(
                        "oliviadb.client.db-class=" + GenDb.class.getName(), "oliviadb.client.aggregate-mappings=off")
                .run(app -> assertThat(app).doesNotHaveBean(ShopRepositories.class));
        context.run(app -> assertThat(app).doesNotHaveBean(ShopRepositories.class));
    }

    @Import(ShopRepositories.class)
    static class Imported {}
}
