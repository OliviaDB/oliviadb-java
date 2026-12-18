// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.aggregate;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.AnnotatedType;
import java.lang.reflect.Method;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * OliviaDB/oliviadb#275: the Javadoc of {@code findAllAfter} says "Pass null for the first page", and Spring
 * Data refuses a null argument of a repository method whose parameter is not declared nullable ("Parameter ...
 * at index 0 ... must not be null"). The cursor parameter of both overloads is {@code @Nullable}.
 */
class FindAllAfterNullableTest {
    @Test
    void theCursorOfBothOverloadsMayBeNull() throws Exception {
        for (Class<?>[] types : new Class<?>[][] {{String.class, int.class}, {String.class, int.class, long.class}}) {
            Method m = AggregateRepository.class.getMethod("findAllAfter", types);
            AnnotatedType cursor = m.getAnnotatedParameterTypes()[0];
            assertThat(cursor.isAnnotationPresent(Nullable.class))
                    .as("findAllAfter(%d parameters): cursor", types.length)
                    .isTrue();
        }
    }
}
