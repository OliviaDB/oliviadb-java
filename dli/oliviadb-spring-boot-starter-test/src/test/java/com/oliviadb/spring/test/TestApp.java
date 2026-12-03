// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.test;

import com.oliviadb.dli.mapping.Field;
import com.oliviadb.dli.mapping.FieldType;
import com.oliviadb.dli.mapping.Key;
import com.oliviadb.dli.mapping.Segment;
import com.oliviadb.spring.repository.DliCrudRepository;
import com.oliviadb.spring.repository.DliRepository;
import com.oliviadb.spring.repository.EnableDliRepositories;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.Bean;

/** The tests' application: the PARTDB database of src/test/resources/dli (written for these tests). */
@SpringBootConfiguration
@EnableAutoConfiguration
@EnableDliRepositories
public class TestApp {
    @Bean
    MeterRegistry meterRegistry() {
        return new SimpleMeterRegistry();
    }

    @Segment(name = "PART", database = "PARTDB", length = 20)
    public record Part(
            @Key @Field(name = "PNO", offset = 0, length = 6)
            String number,

            @Field(name = "PDESC", offset = 6, length = 14) String description) {}

    @Segment(name = "STOCK", database = "PARTDB", length = 10, parent = Part.class)
    public record Stock(
            @Key @Field(name = "LOC", offset = 0, length = 4)
            String location,

            @Field(name = "QTY", offset = 4, length = 6, type = FieldType.PACKED)
            long quantity) {}

    @DliRepository(psb = "PARTPSB")
    public interface Parts extends DliCrudRepository<Part, String> {
        default List<Stock> stock(String part) {
            return findChildren(List.of(part), Stock.class);
        }

        default long totalStock(String part) {
            return stock(part).stream().mapToLong(Stock::quantity).sum();
        }
    }
}
