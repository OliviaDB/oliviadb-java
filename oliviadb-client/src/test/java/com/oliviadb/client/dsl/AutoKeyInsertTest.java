// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

/**
 * OliviaDB/oliviadb#560: a type whose last key part is {@code auto per_parent} is inserted at
 * {@code .../+}, and the new node does not carry that part (spec/schema.md 4.11; docs/network-api.md,
 * "Writes").
 */
class AutoKeyInsertTest {
    record Posting(long seq, BigDecimal amount) {}

    record NewPosting(BigDecimal amount) {}

    record PostingColl(Path path) implements CollPath<Posting, NewPosting> {
        @Override
        public ModelType<Posting> type() {
            return ModelType.<Posting>of("Account/Posting", "sha256:cc")
                    .key("seq", FieldType.INT64)
                    .autoKey()
                    .field(1, "amount", FieldType.decimal(18, 2))
                    .build(m -> new Posting(m.int64("seq"), m.decimal("amount")));
        }
    }

    @Test
    void anInsertGoesToPlusAndSendsNoKeyValue() {
        Path coll = Path.root("Account").key("A1").child("Posting");
        Db.InsertOp op = Db.insertOp(new PostingColl(coll), new NewPosting(new BigDecimal("5.00")), null);
        assertEquals("Account/A1/Posting/+", op.path().text());
        assertEquals("5.00", op.body().path("fields").path("amount").textValue());
        assertEquals(false, op.body().path("fields").has("seq"));
    }
}
