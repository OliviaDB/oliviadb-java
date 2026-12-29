// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.test;

import com.oliviadb.client.model.Repository;
import java.util.Set;
import org.springframework.boot.test.context.filter.annotation.StandardAnnotationCustomizableTypeExcludeFilter;

/**
 * The component scan of a {@link DataOliviaDbTest}: no {@code @Component} unless the annotation includes it, but the
 * model's repositories, which are the data layer.
 */
class DataOliviaDbTypeExcludeFilter extends StandardAnnotationCustomizableTypeExcludeFilter<DataOliviaDbTest> {
    DataOliviaDbTypeExcludeFilter(Class<?> testClass) {
        super(testClass);
    }

    // Both Spring Boot lines ask for the component includes; only they differ in the other two hooks.
    @Override
    protected Set<Class<?>> getComponentIncludes() {
        return Set.of(Repository.class);
    }
}
