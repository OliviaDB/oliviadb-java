// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data;

import static org.assertj.core.api.Assertions.assertThat;

import com.oliviadb.data.aggregate.AggregateMappingsAutoConfiguration;
import com.oliviadb.data.config.OliviaDbDataAutoConfiguration;
import com.oliviadb.spring.OliviaDbAutoConfiguration;
import java.io.File;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPathFactory;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** An application with typed aggregates alone does not ship the DL/I engine (OliviaDB/oliviadb#274). */
class AggregateOnlyTest {
    @Test
    void theModuleDoesNotBringTheDliSystem() throws Exception {
        var pom = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(new File("pom.xml"));
        String optional = XPathFactory.newInstance()
                .newXPath()
                .evaluate("/project/dependencies/dependency[artifactId='oliviadb-dli-mapping']/optional", pom);
        assertThat(optional).isEqualTo("true");
    }

    @Test
    void theAutoConfigurationsStartWithoutTheDliClasses() {
        new ApplicationContextRunner()
                .withClassLoader(new FilteredClassLoader("com.oliviadb.dli"))
                .withConfiguration(AutoConfigurations.of(
                        OliviaDbAutoConfiguration.class,
                        OliviaDbDataAutoConfiguration.class,
                        AggregateMappingsAutoConfiguration.class))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean("oliviaDbTemplate");
                });
    }
}
