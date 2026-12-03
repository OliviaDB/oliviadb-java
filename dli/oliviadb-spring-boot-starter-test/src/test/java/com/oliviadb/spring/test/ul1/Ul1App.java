// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.test.ul1;

import com.oliviadb.dli.mapping.Field;
import com.oliviadb.dli.mapping.FieldType;
import com.oliviadb.dli.mapping.Key;
import com.oliviadb.dli.mapping.Segment;
import com.oliviadb.spring.repository.DliCrudRepository;
import com.oliviadb.spring.repository.DliRepository;
import com.oliviadb.spring.repository.EnableDliRepositories;
import java.math.BigDecimal;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;

/** The ul1 reference suite's database (DBD UDB1) as an application: records and a repository. */
@SpringBootConfiguration
@EnableAutoConfiguration
@EnableDliRepositories
public class Ul1App {
    @Segment(name = "CUST", database = "UDB1", length = 20)
    public record Cust(
            @Key @Field(name = "CNO", offset = 0, length = 6)
            String number,

            @Field(name = "CNAME", offset = 6, length = 14) String name) {}

    @Segment(name = "ACCT", database = "UDB1", length = 16, parent = Cust.class)
    public record Acct(
            @Key @Field(name = "ANO", offset = 0, length = 4)
            String number,

            @Field(name = "BAL", offset = 4, length = 6, type = FieldType.PACKED, scale = 2)
            BigDecimal balance) {}

    @Segment(name = "TXN", database = "UDB1", length = 12, parent = Acct.class)
    public record Txn(
            @Key @Field(name = "TDATE", offset = 0, length = 8)
            String date,

            @Field(name = "TTEXT", offset = 8, length = 4) String text) {}

    @DliRepository(psb = "UL1PSBA")
    public interface Customers extends DliCrudRepository<Cust, String> {}
}
