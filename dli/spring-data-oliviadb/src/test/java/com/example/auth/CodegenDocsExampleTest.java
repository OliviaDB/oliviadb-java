// SPDX-License-Identifier: Apache-2.0
package com.example.auth;

import static org.junit.jupiter.api.Assertions.*;

import com.example.auth.authdb.Autdtl;
import com.example.auth.authdb.Autsum;
import com.example.auth.authdb.AutsumRepository;
import com.oliviadb.data.repository.EnableOliviaDbRepositories;
import com.oliviadb.spring.test.OliviaDbTest;
import java.math.BigDecimal;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The Java example of the core's docs/dli-codegen.md on the classes that {@code oliviadb codegen
 * java} wrote for the core's test database AUTHDB (com.example.auth.authdb, as generated): the
 * same values and the same two lines of output as the Python, Rust and TypeScript examples.
 */
@OliviaDbTest
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class CodegenDocsExampleTest {
    @SpringBootConfiguration
    @EnableAutoConfiguration
    @EnableOliviaDbRepositories(basePackageClasses = AutsumRepository.class)
    static class App {}

    @Autowired
    AutsumRepository accounts;

    @Autowired
    PlatformTransactionManager tm;

    @Test
    void theExampleOfTheDocs() {
        // docs:begin
        var detail = new Autdtl(
                HexFormat.of().parseHex("23001C123456789C"),
                23001,
                123456789,
                "C",
                new BigDecimal("19.99"),
                "4111111111111111",
                "411111",
                "1111111111",
                "SHOP");
        accounts.insert(new Autsum(
                12345678901L,
                42,
                Autsum.SUM_OPEN,
                "A1",
                "B2",
                "C3",
                new BigDecimal("5000.00"),
                1,
                100,
                List.of(detail),
                List.of()));

        new TransactionTemplate(tm).executeWithoutResult(tx -> {
            Autsum found = accounts.findById(12345678901L).orElseThrow();
            for (Autdtl d : found.autdtlList()) {
                System.out.println(d.dtlMerchant() + " " + d.dtlAmount());
            }
            accounts.save(new Autsum(
                    found.sumAcctId(),
                    found.sumCustId(),
                    found.sumStatus(),
                    found.sumFlag1(),
                    found.sumFlag2(),
                    found.sumFlag3(),
                    found.sumLimit(),
                    found.sumCount() + 1,
                    found.sumTotal(),
                    found.autdtlList(),
                    found.autnoteList()));
        });
        new TransactionTemplate(tm).executeWithoutResult(tx -> {
            Autsum after = accounts.findById(12345678901L).orElseThrow();
            System.out.println(after.sumCount() + " " + after.sumLimit());
        });
        // docs:end
        new TransactionTemplate(tm).executeWithoutResult(tx -> {
            Autsum after = accounts.findById(12345678901L).orElseThrow();
            assertEquals(2, after.sumCount());
            assertEquals(new BigDecimal("5000.00"), after.sumLimit());
            assertEquals(
                    List.of("SHOP"),
                    after.autdtlList().stream().map(Autdtl::dtlMerchant).toList());
            assertEquals(new BigDecimal("19.99"), after.autdtlList().get(0).dtlAmount());
            assertEquals("411111", after.autdtlList().get(0).dtlCardBin());
        });
        accounts.deleteById(12345678901L);
    }
}
