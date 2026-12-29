// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import java.math.BigDecimal;

/**
 * A decimal field: {@code min}, {@code max} and an exact {@code sum} (a {@link BigDecimal}).
 *
 * @param <M> the model of the listed nodes
 */
public final class DecimalField<M> extends OrderedField<M, BigDecimal> {
    /** Creates an ordered decimal field descriptor with schema {@code name} and {@code type}. */
    public DecimalField(String name, FieldType<?> type) {
        super(name, type);
    }
}
