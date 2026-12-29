// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring;

import com.oliviadb.dli.CallObserver;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.concurrent.TimeUnit;

/**
 * DL/I calls as Micrometer meters: timer {@code oliviadb.dli.calls} (tags psb, pcb, function,
 * status; status "blank" for a successful call, "WT" when lock waits ran out, "AB" for an
 * abnormal end) and counter {@code oliviadb.dli.lock.waits}.
 */
public class OliviaDbMetrics implements CallObserver {
    private final MeterRegistry reg;

    /** Creates a Micrometer DL/I call observer recording timers and lock-wait counters into {@code reg}. */
    public OliviaDbMetrics(MeterRegistry reg) {
        this.reg = reg;
    }

    @Override
    public void call(String psb, String pcb, String function, String status, long nanos, int lockWaits) {
        Timer.builder("oliviadb.dli.calls")
                .description("DL/I calls")
                .tag("psb", psb)
                .tag("pcb", pcb)
                .tag("function", function)
                .tag("status", status.isBlank() ? "blank" : status)
                .register(reg)
                .record(nanos, TimeUnit.NANOSECONDS);
        if (lockWaits > 0) {
            reg.counter("oliviadb.dli.lock.waits", "psb", psb, "pcb", pcb).increment(lockWaits);
        }
    }
}
