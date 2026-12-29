// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.model;

import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** The states of the objects, by identity and weakly: two records of equal values are two objects. */
final class Tracking {
    private Tracking() {}

    private static final class Id extends WeakReference<Object> {
        private final int hash;

        Id(Object o, ReferenceQueue<Object> queue) {
            super(o, queue);
            hash = System.identityHashCode(o);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            Object mine = get();
            return mine != null && other instanceof Id i && i.get() == mine;
        }
    }

    private static final ReferenceQueue<Object> GONE = new ReferenceQueue<>();
    private static final Map<Id, State> STATES = new ConcurrentHashMap<>();

    static void put(Object o, State s) {
        for (Reference<?> r = GONE.poll(); r != null; r = GONE.poll()) {
            STATES.remove(r);
        }
        STATES.put(new Id(o, GONE), s);
    }

    static State get(Object o) {
        return STATES.get(new Id(o, null));
    }
}
