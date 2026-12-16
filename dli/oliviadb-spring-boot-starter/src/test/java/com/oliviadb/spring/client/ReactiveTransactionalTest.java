// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.dsl.Db;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.annotation.Transactional;

/**
 * OliviaDB/oliviadb#307: {@code @Transactional} on a method that returns a reactive type used to
 * open and commit a transaction around the assembly of the pipeline and run the writes outside it.
 * Spring's behaviour for a non-reactive transaction manager is documented in "Using @Transactional"
 * (https://docs.spring.io/spring-framework/reference/data-access/transaction/declarative/annotations.html):
 * the interceptor calls the {@code PlatformTransactionManager} around the method call. A refusal
 * from the manager reaches the caller at the call.
 */
class ReactiveTransactionalTest {
    static final AtomicInteger BODY = new AtomicInteger();

    static class Service {
        @Transactional
        public Flow.Publisher<Void> reactive() {
            BODY.incrementAndGet();
            return subscriber -> {};
        }

        @Transactional
        public String blocking() {
            BODY.incrementAndGet();
            return "done";
        }
    }

    @Configuration
    @EnableTransactionManagement(proxyTargetClass = true)
    static class Config {
        @Bean
        Db db() {
            return Mockito.spy(new Db(Mockito.mock(OliviaDbClient.class)));
        }

        @Bean
        AggregateTransactionManager transactionManager(Db db) {
            return new AggregateTransactionManager(db);
        }

        @Bean
        Service service() {
            return new Service();
        }
    }

    @Test
    void aReactiveReturnTypeIsRefusedAtTheCallAndABlockingOneRuns() {
        BODY.set(0);
        try (var ctx = new AnnotationConfigApplicationContext(Config.class)) {
            Service service = ctx.getBean(Service.class);
            var e = assertThrows(IllegalTransactionStateException.class, service::reactive);
            assertTrue(e.getMessage().contains("not reactive"), e.getMessage());
            assertEquals(0, BODY.get(), "the method did not run");
            assertEquals("done", service.blocking());
            assertEquals(1, BODY.get());
        }
    }
}
