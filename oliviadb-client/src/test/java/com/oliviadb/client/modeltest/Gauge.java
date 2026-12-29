// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.modeltest;

import com.oliviadb.client.schema.Aggregate;
import com.oliviadb.client.schema.Field;
import com.oliviadb.client.schema.Key;

/** Read with fields the server's data do not all fit: the schema is wider than the class. */
@Aggregate
public record Gauge(
        @Key(type = "string(20)") String id,
        @Field(number = 1) int count,
        @Field(number = 2) Status status,
        @Field(number = 3, type = "int64") Percent load) {
    public record Percent(long value) {
        public Percent {
            if (value < 0 || value > 100) {
                throw new IllegalArgumentException("a percent is 0 to 100");
            }
        }
    }
}
