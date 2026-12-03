// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.ul1;

import com.oliviadb.data.Child;
import com.oliviadb.data.repository.EnableOliviaDbRepositories;
import com.oliviadb.data.repository.OliviaDbRepository;
import com.oliviadb.dli.mapping.Field;
import com.oliviadb.dli.mapping.FieldType;
import com.oliviadb.dli.mapping.Key;
import com.oliviadb.dli.mapping.Segment;
import java.math.BigDecimal;
import java.util.List;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;

/** The ul1 reference suite's database (DBD UDB1) as aggregates: customers, accounts, transactions (its NOTE segments are not mapped). */
@SpringBootConfiguration
@EnableAutoConfiguration
@EnableOliviaDbRepositories(considerNestedRepositories = true)
public class Ul1App {
    @Segment(name = "CUST", database = "UDB1", length = 20)
    public record Cust(
            @Key @Field(name = "CNO", offset = 0, length = 6)
            String number,

            @Field(name = "CNAME", offset = 6, length = 14) String name,
            @Child List<Acct> accounts) {}

    @Segment(name = "ACCT", length = 16)
    public record Acct(
            @Key @Field(name = "ANO", offset = 0, length = 4)
            String number,

            @Field(name = "BAL", offset = 4, length = 6, type = FieldType.PACKED, scale = 2)
            BigDecimal balance,

            @Child List<Txn> transactions) {}

    @Segment(name = "TXN", length = 12)
    public record Txn(
            @Key @Field(name = "TDATE", offset = 0, length = 8)
            String date,

            @Field(name = "TTEXT", offset = 8, length = 4) String text) {}

    public interface Customers extends OliviaDbRepository<Cust, String> {}
}
