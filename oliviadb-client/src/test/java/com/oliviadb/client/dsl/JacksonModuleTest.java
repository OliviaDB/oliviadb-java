// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

/** OliviaDB/oliviadb#112: a model with a Path and a Ref writes as JSON and reads back. */
class JacksonModuleTest {
    record Account(String number, Path path, Ref<Account> owner, Ref<Account> none) {}

    private static final ObjectMapper MAPPER = new ObjectMapper().registerModule(new OliviaDbJacksonModule());

    @Test
    void aPathAndARefAreTheirTextAndComeBack() throws Exception {
        Account a = new Account("A-1", Path.of("Customer/C1/Account/A-1"), new Ref<>("C1"), new Ref<>(""));
        String json = MAPPER.writeValueAsString(a);
        assertEquals("{\"number\":\"A-1\",\"path\":\"Customer/C1/Account/A-1\",\"owner\":\"C1\",\"none\":null}", json);
        assertEquals(a, MAPPER.readValue(json, Account.class));
    }

    @Test
    void withoutTheModuleAPathIsRefused() {
        assertThrows(
                com.fasterxml.jackson.databind.JsonMappingException.class,
                () -> new ObjectMapper().writeValueAsString(Path.of("Customer/C1")));
    }

    // What `oliviadb codegen --lang java` writes for an enum, a variant and a model with children
    // (core: dsl_java.rs; its shape test checks the text, this checks what Jackson does with it).
    enum Kind implements Coded {
        RETAIL("retail", "R"),
        CORPORATE("corporate", "C");

        private final String wire;
        private final String code;

        Kind(String wire, String code) {
            this.wire = wire;
            this.code = code;
        }

        @com.fasterxml.jackson.annotation.JsonValue
        @Override
        public String wire() {
            return wire;
        }

        @Override
        public String code() {
            return code;
        }
    }

    @com.fasterxml.jackson.annotation.JsonTypeInfo(
            use = com.fasterxml.jackson.annotation.JsonTypeInfo.Id.NAME,
            include = com.fasterxml.jackson.annotation.JsonTypeInfo.As.PROPERTY,
            property = "kind")
    @com.fasterxml.jackson.annotation.JsonSubTypes({
        @com.fasterxml.jackson.annotation.JsonSubTypes.Type(value = Detail.Person.class, name = "person"),
        @com.fasterxml.jackson.annotation.JsonSubTypes.Type(value = Detail.Company.class, name = "company")
    })
    sealed interface Detail extends Case permits Detail.Person, Detail.Company {
        record Person(String dob) implements Detail {
            @Override
            public String member() {
                return "person";
            }
        }

        record Company(String regNo) implements Detail {
            @Override
            public String member() {
                return "company";
            }
        }
    }

    record Customer(String id, Kind kind, Detail detail, java.util.List<String> children) {
        @com.fasterxml.jackson.annotation.JsonIgnore
        public boolean isTree() {
            return !children.isEmpty();
        }
    }

    @Test
    void anEnumIsItsWireNameAVariantCarriesItsDiscriminatorAndIsTreeIsNotAProperty() throws Exception {
        Customer c = new Customer("C1", Kind.CORPORATE, new Detail.Company("R-7"), java.util.List.of("a"));
        String json = MAPPER.writeValueAsString(c);
        assertEquals(
                "{\"id\":\"C1\",\"kind\":\"corporate\",\"detail\":{\"kind\":\"company\",\"regNo\":\"R-7\"},\"children\":[\"a\"]}",
                json);
        assertEquals(c, MAPPER.readValue(json, Customer.class));
    }
}
