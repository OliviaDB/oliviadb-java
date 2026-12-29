// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.model;

import com.oliviadb.client.dsl.DecodeException;
import com.oliviadb.client.v2.Version;
import java.util.Optional;

/**
 * What a write answers. A receipt of a write in a transaction is filled when the transaction commits; before that only
 * {@link #address()} is known.
 *
 * {@snippet :
 * import com.oliviadb.client.model.Receipt;
 * Receipt<String> r = null;
 * if (r != null) {
 *     System.out.println(r.address() + " " + r.outcome() + " " + r.replayed() + " " + r.version());
 *     r.value().ifPresent(System.out::println);
 * }
 * }
 *
 * @param <T> the written node's class
 */
public final class Receipt<T> {
    private Address<?> address;
    private boolean done;
    private Version version;
    private Outcome outcome;
    private boolean replayed;
    private Object value;
    private Throwable unreadable;

    Receipt(Address<?> address) {
        this.address = address;
    }

    void at(Address<?> at) {
        this.address = at;
    }

    void fill(Version version, Outcome outcome, boolean replayed, Object value) {
        this.done = true;
        this.version = version;
        this.outcome = outcome;
        this.replayed = replayed;
        this.value = value;
    }

    /** The answer of the committed write could not be read for this receipt: {@link #value} says so. */
    void unreadable(Throwable why) {
        this.unreadable = why;
    }

    private void filled() {
        if (!done) {
            throw new NotLoadedException("the transaction of this write has not committed");
        }
    }

    /**
     * The written node. The address of an insert whose key the server assigns is known after the commit. In a stored
     * result it is null for an operation on a type this {@code EntityDb} was not opened with.
     */
    @SuppressWarnings("unchecked")
    public Address<T> address() {
        if (address == null) {
            filled();
            if (unreadable != null) {
                throw new Unread(version, unreadable);
            }
        }
        return (Address<T>) address;
    }

    /** Returns the commit version assigned to this write; throws {@link NotLoadedException} before the transaction commits. */
    public Version version() {
        filled();
        return version;
    }

    /** Returns the server write outcome ({@code INSERTED}, {@code UPDATED}, {@code DELETED}, ...); throws {@link NotLoadedException} before commit. */
    public Outcome outcome() {
        filled();
        return outcome;
    }

    /** Returns {@code true} when the server replayed a previously committed idempotent write; throws {@link NotLoadedException} before commit. */
    public boolean replayed() {
        filled();
        return replayed;
    }

    /**
     * The node as the write left it, when the server returned it whole.
     *
     * @throws DecodeException when the returned node cannot be read (a value this class does not know, a converter or
     *     constructor that throws). The change is committed all the same and must not be repeated.
     */
    @SuppressWarnings("unchecked")
    public Optional<T> value() {
        filled();
        if (unreadable != null) {
            throw new Unread(version, unreadable);
        }
        return Optional.ofNullable((T) value);
    }

    /** A {@link DecodeException} of a committed write, with what failed as its cause. */
    private static final class Unread extends DecodeException {
        private static final long serialVersionUID = 1L;
        private final Throwable why;

        Unread(Version version, Throwable why) {
            super("the change is committed" + (version == null ? "" : " at version " + version)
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
