// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.test;

import org.springframework.boot.test.context.filter.annotation.StandardAnnotationCustomizableTypeExcludeFilter;

/** The component scan of a {@link DataOliviaDbTest}: no {@code @Component} unless the annotation includes it. */
class DataOliviaDbTypeExcludeFilter extends StandardAnnotationCustomizableTypeExcludeFilter<DataOliviaDbTest> {
    DataOliviaDbTypeExcludeFilter(Class<?> testClass) {
        super(testClass);
    }
}
