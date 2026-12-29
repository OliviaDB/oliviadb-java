// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.modeltest;

import java.math.BigDecimal;

/** A value type: stored as its one component. */
public record Money(BigDecimal amount) {
    public Money {
        if (amount.compareTo(new BigDecimal("1000000000")) > 0) {
            throw new IllegalArgumentException("more than a billion");
        }
    }

    static Money of(String text) {
        return new Money(new BigDecimal(text));
    }
}
