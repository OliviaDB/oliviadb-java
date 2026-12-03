// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.test;

import com.oliviadb.dli.CallObserver;
import java.util.ArrayList;
import java.util.List;

/** The DL/I calls programs made, as the call observer reports them: "PSB FUNC status". */
public final class Calls implements CallObserver {
    private final List<String> calls = new ArrayList<>();

    @Override
    public synchronized void call(String psb, String pcb, String function, String status, long nanos, int lockWaits) {
        calls.add(psb + " " + function + " " + (status.isBlank() ? "--" : status));
    }

    public synchronized void reset() {
        calls.clear();
    }

    public synchronized List<String> list() {
        return List.copyOf(calls);
    }

    public synchronized int count() {
        return calls.size();
    }

    /** Calls with this function code. */
    public synchronized long count(String function) {
        return calls.stream().filter(c -> c.split(" ")[1].equals(function)).count();
    }
}
