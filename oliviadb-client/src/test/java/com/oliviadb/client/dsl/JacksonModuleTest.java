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
        Account a = new Account("A-1", Path.of("Customer/C1/Account/A-1"), new Ref<>("C1"), null);
        String json = MAPPER.writeValueAsString(a);
        assertEquals("{\"number\":\"A-1\",\"path\":\"Customer/C1/Account/A-1\",\"owner\":\"C1\",\"none\":null}", json);
        assertEquals(a, MAPPER.readValue(json, Account.class));
    }

    // OliviaDB/oliviadb#344: no reference is null; an empty text from older data is still read.
    @Test
    void aNullRefReadsAsNullAndAnEmptyTextStillReads() throws Exception {
        Account none = MAPPER.readValue("{\"number\":\"A-1\",\"owner\":null}", Account.class);
        assertNull(none.owner());
        assertNull(none.none());
        Account old = MAPPER.readValue("{\"number\":\"A-1\",\"owner\":\"\"}", Account.class);
        assertEquals(new Ref<>(""), old.owner());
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

    // What codegen writes for a model with children: a Children<T> component and the path. OliviaDB/oliviadb#267.
    record Entry(String id, Path path) {}

    record Acct(String number, Children<Entry> entries, Path path) {
        @com.fasterxml.jackson.annotation.JsonIgnore
        public boolean isTree() {
            return entries.isRead();
        }
    }

    record Owner(String id, Children<Acct> accounts, Path path) {}

    @Test
    void aModelWithChildrenReadsBackAsItWasWritten() throws Exception {
        Owner o = new Owner(
                "C1",
                Children.of(java.util.List.of(
                        new Acct(
                                "A-1",
                                Children.of(java.util.List.of(new Entry("1", Path.of("Customer/C1/Acct/A-1/Entry/1")))),
                                Path.of("Customer/C1/Acct/A-1")),
                        new Acct("A-2", Children.notRead(), Path.of("Customer/C1/Acct/A-2")))),
                Path.of("Customer/C1"));
        String json = MAPPER.writeValueAsString(o);
        // An unread list is null, not an empty array that would say "no children".
        assertEquals(
                "{\"id\":\"C1\",\"accounts\":[{\"number\":\"A-1\",\"entries\":[{\"id\":\"1\",\"path\":\"Customer/C1/Acct/A-1/Entry/1\"}],"
                        + "\"path\":\"Customer/C1/Acct/A-1\"},{\"number\":\"A-2\",\"entries\":null,\"path\":\"Customer/C1/Acct/A-2\"}],"
                        + "\"path\":\"Customer/C1\"}",
                json);
        Owner back = MAPPER.readValue(json, Owner.class);
        assertEquals(o, back);
        assertTrue(back.accounts().isRead());
        assertTrue(back.accounts().get(0).entries().isRead());
        assertFalse(back.accounts().get(1).entries().isRead());
        assertEquals(
                "Customer/C1/Acct/A-1/Entry/1",
                back.accounts().get(0).entries().get(0).path().text());
    }

    @Test
    void aMemberThatIsMissingOrNullIsAnUnreadChildList() throws Exception {
        Owner none = MAPPER.readValue("{\"id\":\"C1\",\"path\":\"Customer/C1\"}", Owner.class);
        assertFalse(none.accounts().isRead());
        Owner empty = MAPPER.readValue("{\"id\":\"C1\",\"accounts\":[],\"path\":\"Customer/C1\"}", Owner.class);
        assertTrue(empty.accounts().isRead());
        assertTrue(empty.accounts().isEmpty());
        assertThrows(
                com.fasterxml.jackson.databind.JsonMappingException.class,
                () -> MAPPER.readValue("{\"id\":\"C1\",\"accounts\":{}}", Owner.class));
    }

    @Test
    void theModuleIsFoundByFindAndRegisterModules() throws Exception {
        ObjectMapper found = new ObjectMapper().findAndRegisterModules();
        Acct a = new Acct("A-1", Children.of(java.util.List.of()), Path.of("Customer/C1/Acct/A-1"));
        assertEquals(a, found.readValue(found.writeValueAsString(a), Acct.class));
        assertTrue(java.util.ServiceLoader.load(com.fasterxml.jackson.databind.Module.class).stream()
                .anyMatch(m -> m.type() == OliviaDbJacksonModule.class));
    }
}
