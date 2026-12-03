// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli.mapping;

import java.math.BigDecimal;

/** The ul1 reference suite's segments (its DBD UDB1) as records, written for the tests. */
final class Ul1Records {
    private Ul1Records() {}

    @Segment(name = "CUST", database = "UDB1", length = 20)
    record Cust(
            @Key @Field(name = "CNO", offset = 0, length = 6)
            String number,

            @Field(name = "CNAME", offset = 6, length = 14) String name) {}

    /** BAL is TYPE=P in the DBD; the tests read it with two decimal places. */
    @Segment(name = "ACCT", database = "UDB1", length = 16, parent = Cust.class)
    record Acct(
            @Key @Field(name = "ANO", offset = 0, length = 4)
            String number,

            @Field(name = "BAL", offset = 4, length = 6, type = FieldType.PACKED, scale = 2)
            BigDecimal balance) {}

    /** TDATE is characters in the DBD; its digits read as unsigned zoned decimal too. */
    @Segment(name = "TXN", database = "UDB1", length = 12, parent = Acct.class)
    record Txn(
            @Key @Field(name = "TDATE", offset = 0, length = 8, type = FieldType.ZONED, signed = false)
            long date,

            @Field(name = "TTEXT", offset = 8, length = 4) String text) {}
}
