// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client.test;

import com.oliviadb.gen.sdk.sdk.SdkDb;
import com.oliviadb.gen.sdk.sdk.Shelf;
import com.oliviadb.gen.sdk.sdk.ShelfColl;
import com.oliviadb.gen.sdk.sdk.ShelfPath;
import com.oliviadb.spring.client.AggregateTemplate;
import com.oliviadb.spring.client.AggregateTemplateRepository;
import com.oliviadb.spring.client.AsOf;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.stereotype.Repository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** An application of the typed client on tools/sdk.olv (the test server's schema). */
@SpringBootApplication
public class ClientApp {
    /** The observations the client made, as {@code name:operation:outcome}. */
    static final java.util.List<String> OBSERVED = new java.util.concurrent.CopyOnWriteArrayList<>();

    @Bean
    io.micrometer.observation.ObservationRegistry observationRegistry() {
        var reg = io.micrometer.observation.ObservationRegistry.create();
        reg.observationConfig().observationHandler(new io.micrometer.observation.ObservationHandler<>() {
            @Override
            public boolean supportsContext(io.micrometer.observation.Observation.Context c) {
                return true;
            }

            @Override
            public void onStop(io.micrometer.observation.Observation.Context c) {
                OBSERVED.add(c.getName() + ":"
                        + c.getLowCardinalityKeyValue("operation").getValue() + ":"
                        + c.getLowCardinalityKeyValue("outcome").getValue());
            }
        });
        return reg;
    }

    @Bean
    MeterRegistry meterRegistry() {
        return new SimpleMeterRegistry();
    }

    @Repository
    public static class Shelves extends AggregateTemplateRepository<Shelf, Shelf.New, String, ShelfPath, ShelfColl> {
        public Shelves(AggregateTemplate<?> t) {
            super(t, Shelf::key, Shelf.all());
        }

        public void relabel(String id, String label) {
            template.update(path(id), p -> p.setLabel(label));
        }
    }

    @Service
    public static class Library {
        final AggregateTemplate<?> aggregates;
        final Shelves shelves;

        public Library(AggregateTemplate<?> aggregates, Shelves shelves) {
            this.aggregates = aggregates;
            this.shelves = shelves;
        }

        /** Inserts every shelf, then fails when asked: all or nothing. */
        @Transactional
        public void addAll(List<String> ids, boolean fail) {
            for (String id : ids) {
                shelves.insert(new Shelf.New(id, "label " + id, 0));
            }
            if (fail) {
                throw new IllegalStateException("fail after the inserts");
            }
        }

        /** Relabels on the condition that the shelf is as it was at version v. */
        @Transactional
        public void relabelIfUnchanged(String id, String label, long v) {
            aggregates.unchangedSince(Shelf.key(id), v);
            shelves.relabel(id, label);
        }

        @Transactional(readOnly = true)
        public void writeReadOnly(String id) {
            shelves.insert(new Shelf.New(id, "x", 0));
        }

        public String labelAt(String id, @AsOf long version) {
            return aggregates.get(Shelf.key(id)).label();
        }

        public String labelNow(String id) {
            return aggregates.get(Shelf.key(id)).label();
        }

        public SdkDb db() {
            return (SdkDb) aggregates.db();
        }
    }
}
