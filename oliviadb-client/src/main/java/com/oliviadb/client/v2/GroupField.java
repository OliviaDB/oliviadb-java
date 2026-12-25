// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.v2;

/**
 * A field of the read type {@code R} that the profile shows as stored (the generated {@code ...Fields}):
 * {@code V2Db.groupBy} takes it (spec {@code sdk-dsl.md} 3.5).
 *
 * @param <R> the read type
 * @param <T> the field's type
 */
public class GroupField<R, T> {
    private final String name;
    private final Codec<T> codec;

    /**
     * Used by generated code.
     *
     * @param name the field's name in the schema
     * @param codec the field's codec
     */
    public GroupField(String name, Codec<T> codec) {
        this.name = name;
        this.codec = codec;
    }

    /**
     * The name the request carries.
     *
     * @return the name
     */
    public final String name() {
        return name;
    }

    /**
     * The field's codec.
     *
     * @return the codec
     */
    public final Codec<T> codec() {
        return codec;
    }

    /**
     * The group key {@code year(field)}: the value cut to the first day of its year.
     *
     * @param f a date or timestamp field
     * @param <R> the read type
     * @return the key
     */
    public static <R> GroupField<R, java.time.LocalDate> year(GroupField<R, ? extends java.time.temporal.Temporal> f) {
        return new GroupField<>("year(" + f.name() + ")", Codecs.DATE);
    }

    /**
     * The group key {@code month(field)}.
     *
     * @param f a date or timestamp field
     * @param <R> the read type
     * @return the key
     */
    public static <R> GroupField<R, java.time.LocalDate> month(GroupField<R, ? extends java.time.temporal.Temporal> f) {
        return new GroupField<>("month(" + f.name() + ")", Codecs.DATE);
    }

    /**
     * The group key {@code day(field)}.
     *
     * @param f a date or timestamp field
     * @param <R> the read type
     * @return the key
     */
    public static <R> GroupField<R, java.time.LocalDate> day(GroupField<R, ? extends java.time.temporal.Temporal> f) {
        return new GroupField<>("day(" + f.name() + ")", Codecs.DATE);
    }
}
