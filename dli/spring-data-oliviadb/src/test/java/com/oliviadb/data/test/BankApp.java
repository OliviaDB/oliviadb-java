// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.test;

import com.oliviadb.data.AsOf;
import com.oliviadb.data.Child;
import com.oliviadb.data.Indexed;
import com.oliviadb.data.Scan;
import com.oliviadb.data.repository.EnableOliviaDbRepositories;
import com.oliviadb.data.repository.OliviaDbRepository;
import com.oliviadb.dli.mapping.Field;
import com.oliviadb.dli.mapping.FieldType;
import com.oliviadb.dli.mapping.Key;
import com.oliviadb.dli.mapping.Segment;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.ScrollPosition;
import org.springframework.data.domain.Slice;
import org.springframework.data.domain.Window;
import org.springframework.transaction.annotation.Transactional;

/**
 * The tests' application: the BANKDB database of src/test/resources/dli (written for these
 * tests: customers with a secondary index on the name, accounts with a packed balance,
 * transactions with a non-unique date key) as aggregates.
 */
@SpringBootConfiguration
@EnableAutoConfiguration
@EnableOliviaDbRepositories(considerNestedRepositories = true)
public class BankApp {
    /** The writes the mapping announced to the layout hook: "FUNC NODE layout-id variant". */
    public static final java.util.List<String> WRITES =
            java.util.Collections.synchronizedList(new java.util.ArrayList<>());

    @org.springframework.context.annotation.Bean
    com.oliviadb.data.layout.WriterLayoutHook recordingHook() {
        return (program, pcb, function, layout, variant) ->
                WRITES.add(function + " " + layout.nodeType() + " " + layout.id() + " " + variant);
    }

    @Segment(name = "CUST", database = "BANKDB", length = 30)
    public record Customer(
            @Key @Field(name = "CNO", offset = 0, length = 6)
            String number,

            @Indexed(index = "BANKXN", field = "XNAME") @Field(name = "NAME", offset = 6, length = 12)
            String name,

            @Field(name = "CITY", offset = 18, length = 12) String city,
            @Child List<Account> accounts) {
        public Customer withAccounts(List<Account> a) {
            return new Customer(number, name, city, a);
        }

        public Customer withCity(String c) {
            return new Customer(number, name, c, accounts);
        }
    }

    @Segment(name = "ACCT", length = 16)
    public record Account(
            @Key @Field(name = "ANO", offset = 0, length = 4)
            String number,

            @Field(name = "BAL", offset = 4, length = 6, type = FieldType.PACKED, scale = 2)
            BigDecimal balance,

            @Child List<Txn> transactions) {}

    @Segment(name = "TXN", length = 16)
    public record Txn(
            @Key @Field(name = "TDATE", offset = 0, length = 8)
            String date,

            @Field(name = "AMT", offset = 8, length = 6, type = FieldType.PACKED, scale = 2)
            BigDecimal amount) {}

    /** A closed interface projection: only the name is read (field sensitivity). */
    public interface NameOnly {
        String getNumber();

        String getName();
    }

    /** Only the city: in the field-sensitive view it follows the key directly (offset 6, not 18). */
    public interface CityOnly {
        String getCity();
    }

    /** A DTO projection. */
    public record CityOf(String name, String city) {}

    public interface Customers extends OliviaDbRepository<Customer, String> {
        Optional<Customer> findByNumber(String number);

        List<Customer> findByNumberStartingWith(String prefix);

        List<Customer> findByNumberBetween(String from, String to);

        Stream<Customer> findByNumberGreaterThan(String number);

        List<Customer> findByName(String name);

        List<Customer> findByNumberStartingWithAndCity(String prefix, String city);

        Slice<Customer> findByNumberGreaterThanEqual(String number, Pageable page);

        Page<Customer> findByNumberLessThan(String number, Pageable page);

        Window<Customer> findFirst2ByNumberGreaterThanEqual(String number, ScrollPosition position);

        List<NameOnly> findNamesByNumberStartingWith(String prefix);

        List<CityOf> findCitiesByNameStartingWith(String prefix);

        List<CityOnly> findCityOnlyByNumberStartingWith(String prefix);

        long countByNumberStartingWith(String prefix);

        boolean existsByName(String name);

        @Scan
        List<Customer> findByCity(String city);

        @Transactional(readOnly = true)
        List<Customer> findByNumberLessThanEqual(String number);

        List<Customer> findByNumberGreaterThan(String number, @AsOf long version);
    }
}
