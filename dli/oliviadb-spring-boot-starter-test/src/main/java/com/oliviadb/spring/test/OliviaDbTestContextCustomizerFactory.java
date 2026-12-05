// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.core.env.MapPropertySource;
import org.springframework.test.context.ContextConfigurationAttributes;
import org.springframework.test.context.ContextCustomizer;
import org.springframework.test.context.ContextCustomizerFactory;
import org.springframework.test.context.MergedContextConfiguration;

/** Gives each {@link OliviaDbTest} context a store in a new temporary directory, removed when the context closes. */
public class OliviaDbTestContextCustomizerFactory implements ContextCustomizerFactory {
    @Override
    public ContextCustomizer createContextCustomizer(Class<?> testClass, List<ContextConfigurationAttributes> attrs) {
        // Only for @OliviaDbTest: other test contexts (the typed client's) get no DL/I store.
        if (!org.springframework.core.annotation.MergedAnnotations.from(
                        testClass, org.springframework.core.annotation.MergedAnnotations.SearchStrategy.TYPE_HIERARCHY)
                .isPresent(OliviaDbTest.class)) {
            return null;
        }
        return new Customizer();
    }

    static final class Customizer implements ContextCustomizer {
        @Override
        public void customizeContext(ConfigurableApplicationContext ctx, MergedContextConfiguration cfg) {
            Path dir;
            try {
                dir = Files.createTempDirectory("oliviadb-test");
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            // Lowest precedence among the test's sources: explicit properties win.
            ctx.getEnvironment()
                    .getPropertySources()
                    .addLast(new MapPropertySource(
                            "oliviaDbTest", Map.of("oliviadb.data-dir", dir.toString(), "oliviadb.sync", "false")));
            ctx.addApplicationListener(e -> {
                if (e instanceof ContextClosedEvent) {
                    try (Stream<Path> s = Files.walk(dir)) {
                        s.sorted(Comparator.reverseOrder())
                                .forEach(p -> p.toFile().delete());
                    } catch (IOException ignored) {
                        // a leftover temporary directory
                    }
                }
            });
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Customizer;
        }

        @Override
        public int hashCode() {
            return Customizer.class.hashCode();
        }
    }
}
