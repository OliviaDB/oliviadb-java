// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.modeltest;

import com.oliviadb.client.schema.Aggregate;
import com.oliviadb.client.schema.Case;
import com.oliviadb.client.schema.Discriminator;
import com.oliviadb.client.schema.EntityVersion;
import com.oliviadb.client.schema.Field;
import com.oliviadb.client.schema.Index;
import com.oliviadb.client.schema.Key;
import com.oliviadb.client.schema.Profile;
import com.oliviadb.client.schema.UnknownCase;
import com.oliviadb.client.v2.Version;
import java.time.LocalDate;

/** The classes of {@code conformance/model-variants.json}: a sealed abstract class with entities as its cases. */
@Aggregate(discriminator = "kind")
@Index(name = "party_by_name", fields = "name")
@Index(name = "party_by_reg", fields = "reg_no", unique = true)
@Profile(
        name = "app",
        service = "app",
        settings = {"consistency strong, as_of allowed", "idempotency keep 1d", "txn scope cross max 8 records"},
        grants = {
            "get Party/{id}/**",
            "list Party limit 100",
            "insert Party",
            "update Party/{id}",
            "delete Party/{id}",
            "lookup party_by_name -> Party",
            "lookup party_by_reg -> Party"
        })
abstract sealed class Party permits NaturalPerson, Organisation, OtherParty {
    @Key(type = "string(32)")
    String id;

    @Field(type = "string(80)")
    String name;

    @EntityVersion
    Version version;

    String label() {
        return name + " (" + getClass().getSimpleName() + ")";
    }
}

@Case(name = "person", code = "P")
final class NaturalPerson extends Party {
    @Field
    LocalDate born;

    @Field(type = "string(20)")
    String nick;

    NaturalPerson() {}

    NaturalPerson(String id, String name, LocalDate born, String nick) {
        this.id = id;
        this.name = name;
        this.born = born;
        this.nick = nick;
    }
}

@Case(name = "company", code = "C")
@Case(name = "trust", code = "T")
final class Organisation extends Party {
    @Discriminator
    String kind;

    @Field(type = "string(20)")
    String reg_no;

    Organisation() {}

    Organisation(String id, String name, String kind, String regNo) {
        this.id = id;
        this.name = name;
        this.kind = kind;
        this.reg_no = regNo;
    }
}

@UnknownCase
final class OtherParty extends Party {
    @Discriminator
    String kind;
}

/** A sealed interface with records as its cases: what it declares as methods is common. */
@Aggregate(discriminator = "form")
sealed interface Asset permits Car, Flat {
    String id();

    String owner();
}

@Case(name = "car", code = "c")
record Car(
        @Key(type = "string(32)") String id,
        @Field(type = "string(80)") String owner,
        @Field(type = "string(16)") String plate)
        implements Asset {}

@Case(name = "flat", code = "f")
record Flat(
        @Key(type = "string(32)") String id,
        @Field(type = "string(80)") String owner,
        @Field(type = "int32") int rooms) implements Asset {}
