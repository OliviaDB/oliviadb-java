// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

/** A numeric update result, available as a key to later operations in the same transaction. */
public final class Bound<T extends Number> {
    private final Txn txn;
    private final String name;
    private final int operation;
    private final AddedField<?, T> field;
    private volatile T value;

    Bound(Txn txn, String name, int operation, AddedField<?, T> field) {
        this.txn = txn;
        this.name = name;
        this.operation = operation;
        this.field = field;
    }

    /** The result of the add. Only available after the transaction commits. */
    public T value() {
        T result = value;
        if (result == null) {
            throw new IllegalStateException("the transaction has not returned the bound value of " + field.name());
        }
        return result;
    }

    String key(Txn owner) {
        if (owner != txn) {
            throw new IllegalArgumentException("a bound key belongs to a different transaction");
        }
        return "$" + name;
    }

    void resolve(Written answer) {
        T decoded = operation >= answer.results().size()
                ? null
                : field.decode(
                        answer.results().get(operation).json().path("values").path(field.name()));
        if (decoded == null) {
            throw new DecodeException("update " + (operation + 1) + ": no bound value for " + field.name());
        }
        value = decoded;
    }
}
