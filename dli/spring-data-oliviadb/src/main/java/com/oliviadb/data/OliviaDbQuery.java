// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * A query over the roots of an aggregate type, as DL/I calls: the PCB (the database's own
 * sequence, or a secondary index's with {@link #index}), the qualification of the root SSA
 * ({@link #where}: on the key, or on the index's search field), a filter applied to what the
 * calls return ({@link #filter}), a field-sensitive view ({@link #view}: only those
 * properties are read), and how many to skip and return. Immutable; each method returns a
 * changed copy.
 */
public final class OliviaDbQuery {
    /** A comparison in the root SSA. {@code PREFIX}: a character field starting with the value. */
    public enum Op {
        /** Equal ({@code =}). */
        EQ,
        /** Strictly greater than ({@code >}). */
        GT,
        /** Greater than or equal ({@code >=}). */
        GE,
        /** Strictly less than ({@code <}). */
        LT,
        /** Less than or equal ({@code <=}). */
        LE,
        /** Character field starts with the given prefix. */
        PREFIX
    }

    /** A qualification term: a property (the key, or the indexed property), an operator, a value. */
    public record Term(String property, Op op, Object value) {}

    final Class<?> type;
    final String index;
    final List<Term> terms;
    final Predicate<Function<String, Object>> filter;
    final List<String> view;
    final long offset;
    final long limit;
    final Object after;
    final Object continuation;

    private OliviaDbQuery(
            Class<?> type,
            String index,
            List<Term> terms,
            Predicate<Function<String, Object>> filter,
            List<String> view,
            long offset,
            long limit,
            Object after,
            Object continuation) {
        this.type = type;
        this.index = index;
        this.terms = List.copyOf(terms);
        this.filter = filter;
        this.view = view == null ? null : List.copyOf(view);
        this.offset = offset;
        this.limit = limit;
        this.after = after;
        this.continuation = continuation;
    }

    /** Every root of an aggregate type, in the database's sequence. */
    public static OliviaDbQuery of(Class<?> rootType) {
        return new OliviaDbQuery(rootType, null, List.of(), null, null, 0, -1, null, null);
    }

    /** Read in the sequence of the secondary index on this property (its {@code @Indexed}); terms then qualify its search field. */
    public OliviaDbQuery index(String property) {
        return new OliviaDbQuery(type, property, terms, filter, view, offset, limit, after, continuation);
    }

    /** A term of the root SSA (AND with the others). */
    public OliviaDbQuery where(String property, Op op, Object value) {
        List<Term> t = new ArrayList<>(terms);
        t.add(new Term(property, op, value));
        return new OliviaDbQuery(type, index, t, filter, view, offset, limit, after, continuation);
    }

    /** Keep only the roots the predicate accepts (given a property's value by name). */
    public OliviaDbQuery filter(Predicate<Function<String, Object>> f) {
        return new OliviaDbQuery(
                type, index, terms, filter == null ? f : filter.and(f), view, offset, limit, after, continuation);
    }

    /** Read only these root properties (field sensitivity); the rows are then maps by property name. */
    public OliviaDbQuery view(List<String> properties) {
        return new OliviaDbQuery(type, index, terms, filter, properties, offset, limit, after, continuation);
    }

    /** Returns a copy that skips the first {@code n} matching roots. */
    public OliviaDbQuery skip(long n) {
        return new OliviaDbQuery(type, index, terms, filter, view, n, limit, after, continuation);
    }

    /** Returns a copy returning at most {@code n} matching roots (negative means unlimited). */
    public OliviaDbQuery limit(long n) {
        return new OliviaDbQuery(type, index, terms, filter, view, offset, n, after, continuation);
    }

    /** Only roots whose key is greater than this one (keyset paging; key-sequenced databases). */
    public OliviaDbQuery after(Object key) {
        return new OliviaDbQuery(type, index, terms, filter, view, offset, limit, key, continuation);
    }

    /**
     * Identifies the query and its arguments: within one unit of work a later page of the
     * same query (offset where the previous page ended) goes on from the PCB's position
     * instead of reading from the start.
     */
    public OliviaDbQuery continuation(Object id) {
        return new OliviaDbQuery(type, index, terms, filter, view, offset, limit, after, id);
    }

    /** Returns the root entity class targeted by this query. */
    public Class<?> type() {
        return type;
    }

    /** Returns the secondary-index property name, or {@code null} for primary key sequence. */
    public String index() {
        return index;
    }

    /** Returns the immutable list of root SSA qualification terms. */
    public List<Term> terms() {
        return terms;
    }

    /** Returns the field-sensitive projection property list, or {@code null} for full entities. */
    public List<String> view() {
        return view;
    }

    @Override
    public String toString() {
        return "OliviaDbQuery[" + type.getSimpleName() + (index == null ? "" : " by index on " + index) + " " + terms
                + (filter == null ? "" : " filtered") + (view == null ? "" : " view " + view) + "]";
    }
}
