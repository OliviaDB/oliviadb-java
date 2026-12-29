// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.modeltest;

import com.oliviadb.client.model.Ref;
import com.oliviadb.client.model.Refusal;
import com.oliviadb.client.schema.Aggregate;
import com.oliviadb.client.schema.Field;
import com.oliviadb.client.schema.Index;
import com.oliviadb.client.schema.Key;
import java.time.LocalDate;
import java.util.Optional;

/** A record root: unique email, a listing index, a stored reference, a code and a date. */
@Aggregate(notFound = Person.Missing.class)
@Index(name = "person_by_email", fields = "email", unique = true, raises = Person.EmailTaken.class)
@Index(
        name = "person_by_city",
        fields = {"city", "rank"})
public record Person(
        @Key(type = "string(36)") String id,
        @Field(number = 1, type = "string(80)") String email,
        @Field(number = 2, type = "string(40)") String city,
        @Field(number = 3) int rank,
        @Field(number = 4) Status status,
        @Field(number = 5, type = "string(80)") Optional<String> note,
        @Field(number = 6, optional = true) LocalDate born,
        @Field(number = 7) Optional<Ref<Person>> referrer) {

    public static final class Missing extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Missing(Refusal refusal) {
            super("no person " + refusal.address());
        }
    }

    public static final class EmailTaken extends RuntimeException {
        private static final long serialVersionUID = 1L;
        final transient Refusal refusal;

        EmailTaken(Refusal refusal) {
            super("email taken: " + refusal.index());
            this.refusal = refusal;
        }
    }

    static Person of(String id, String city, int rank) {
        return new Person(id, id + "@example.com", city, rank, Status.ACTIVE, Optional.empty(), null, Optional.empty());
    }
}
