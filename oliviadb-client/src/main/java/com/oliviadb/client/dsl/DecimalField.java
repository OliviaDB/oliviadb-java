// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import java.math.BigDecimal;

/**
 * A decimal field: {@code min}, {@code max} and an exact {@code sum} (a {@link BigDecimal}).
 *
 * @param <M> the model of the listed nodes
 */
public final class DecimalField<M> extends OrderedField<M, BigDecimal> {
    public DecimalField(String name, FieldType<?> type) {
        super(name, type);
    }
}
