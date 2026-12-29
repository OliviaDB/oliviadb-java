// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.schema;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * A declared condition of the node type: {@code condition NAME: EXPRESSION} of the schema language. An expression on
 * the result starts with {@code after }.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
@Repeatable(Conditions.class)
public @interface Condition {
    /** Condition name unique within this node type. */
    String name();

    /** Schema-language boolean expression (prefix with {@code "after "} for post-update conditions). */
    String value();

    /** What a refusal of this condition becomes; a constructor from {@code Refusal}. */
    Class<? extends RuntimeException> raises() default RuntimeException.class;
}
