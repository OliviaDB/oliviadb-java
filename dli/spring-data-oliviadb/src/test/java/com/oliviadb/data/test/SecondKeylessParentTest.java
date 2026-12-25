// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.test;

import static org.junit.jupiter.api.Assertions.*;

import com.oliviadb.data.Child;
import com.oliviadb.data.repository.OliviaDbRepository;
import com.oliviadb.dli.mapping.Field;
import com.oliviadb.dli.mapping.Key;
import com.oliviadb.dli.mapping.Segment;
import com.oliviadb.spring.test.OliviaDbTest;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * A segment inserted under the second of two parents without a sequence field stays under it:
 * the mapping positions on the parent and inserts with command code V, "use the position that is
 * established at that level and above as a qualification" (IMS 13, "Command code reference").
 */
@OliviaDbTest
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class SecondKeylessParentTest {
    @Segment(name = "CUST", database = "NOTEDB", length = 4)
    public record Cust(
            @Key @Field(name = "CNO", offset = 0, length = 4)
            String number,

            @Child List<Note> notes) {}

    @Segment(name = "NOTE", length = 8)
    public record Note(
            @Field(name = "TEXT", offset = 0, length = 8) String text,
            @Child List<Line> lines) {}

    @Segment(name = "LINE", length = 8)
    public record Line(
            @Key @Field(name = "LNO", offset = 0, length = 8)
            String number) {}

    public interface Custs extends OliviaDbRepository<Cust, String> {}

    @Autowired
    Custs custs;

    @Autowired
    PlatformTransactionManager tm;

    @Test
    void theChildStaysUnderItsParent() {
        List<Note> notes =
                List.of(new Note("first", List.of(new Line("A"))), new Note("second", List.of(new Line("B"))));
        custs.insert(new Cust("C001", notes));
        // Read in a unit of work of its own, the lazy collections inside it.
        new TransactionTemplate(tm).executeWithoutResult(tx -> {
            Cust read = custs.findById("C001").orElseThrow();
            assertEquals(
                    List.of("A"),
                    read.notes().get(0).lines().stream().map(Line::number).toList());
            assertEquals(
                    List.of("B"),
                    read.notes().get(1).lines().stream().map(Line::number).toList());
        });
    }
}
