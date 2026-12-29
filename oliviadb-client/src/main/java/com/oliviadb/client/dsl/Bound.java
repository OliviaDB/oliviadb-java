// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import com.oliviadb.client.OliviaDbException;

/** A numeric update result, available as a key to later operations in the same transaction. */
public final class Bound<T extends Number> {
    private final Txn txn;
    private final String name;
    private final int operation;
    private final AddedField<?, T> field;
    private volatile T value;
    private volatile boolean resultsOmitted;
    private volatile long committedVersion;
    private volatile Throwable unreadable;

    Bound(Txn txn, String name, int operation, AddedField<?, T> field) {
        this.txn = txn;
        this.name = name;
        this.operation = operation;
        this.field = field;
    }

    /**
     * The result of the add. Only available after the transaction commits.
     *
     * @return the value the server bound
     * @throws OliviaDbException.OutcomeUnknownException when the transaction committed but the
     *     server left its per-operation results out of the answer ({@code results_omitted}): the
     *     write is applied and must not be sent again; read the data back for the value
     * @throws DecodeException when the returned value cannot be read; the write is applied all the same and
     *     must not be sent again
     */
    public T value() {
        Throwable why = unreadable;
        if (why != null) {
            throw new Unread(committedVersion, why);
        }
        T result = value;
        if (result == null && resultsOmitted) {
            throw OliviaDbException.committedResultsUnknown(
                    committedVersion, "the bound value of " + field.name() + " is not in the answer");
        }
        if (result == null) {
            throw new IllegalStateException("the bound value of " + field.name() + " is read after the outermost "
                    + "transaction commits: the transaction has not committed yet (inside a @Transactional method, "
                    + "or a TransactionTemplate that joined an outer transaction, read it after that call returns)");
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
        if (answer.resultsOmitted()) {
            // The write is committed; only the values are missing. Not an error of the commit
            // (a generic retry would send a committed write again): value() says so.
            committedVersion = answer.version();
            resultsOmitted = true;
            return;
        }
        // The write is committed: what cannot be read is said by value(), nothing is thrown from here.
        try {
            T decoded = operation >= answer.results().size()
                    ? null
                    : field.decode(answer.results()
                            .get(operation)
                            .json()
                            .path("values")
                            .path(field.name()));
            if (decoded == null) {
                throw new DecodeException("update " + (operation + 1) + ": no bound value for " + field.name());
            }
            value = decoded;
        } catch (VirtualMachineError e) {
            throw e;
        } catch (Throwable e) {
            committedVersion = answer.version();
            unreadable = e;
        }
    }

    /** A {@link DecodeException} of a committed write, with what failed as its cause. */
    private static final class Unread extends DecodeException {
        private static final long serialVersionUID = 1L;
        private final Throwable why;

        Unread(long version, Throwable why) {
            super("the change is committed" + (version == 0 ? "" : " at version " + version)
                    + " and must not be repeated; its returned value cannot be read: "
                    + (why.getMessage() == null ? why.getClass().getName() : why.getMessage()));
            this.why = why;
        }

        @Override
        public synchronized Throwable getCause() {
            return why;
        }
    }
}
