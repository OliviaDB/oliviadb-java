// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.v2;

/**
 * A field with an order: {@code V2Db.min} and {@code V2Db.max} take it.
 *
 * @param <R> the read type
 * @param <T> the field's type
 */
public class OrderField<R, T> extends GroupField<R, T> {
    /**
     * Used by generated code.
     *
     * @param name the field's name in the schema
     * @param codec the field's codec
     */
    public OrderField(String name, Codec<T> codec) {
        super(name, codec);
    }
}
