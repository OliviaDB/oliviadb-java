// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli;

/**
 * Told about every DL/I call a program makes (metrics, tracing). Called on the program's
 * thread after the call; must not call DL/I itself.
 */
@FunctionalInterface
public interface CallObserver {
    /**
     * Records one completed DL/I call.
     *
     * @param psb the program's PSB
     * @param pcb the PCB's DBD name ("IOPCB" for the I/O PCB)
     * @param function the function code ("GU", "ISRT", ...)
     * @param status the status code (blank: "  "), or "WT" when waits for locks ran out,
     *     "AB" when the program ended abnormally
     * @param nanos the call's duration, waits for locks included
     * @param lockWaits how many times the call waited for another program's lock
     */
    void call(String psb, String pcb, String function, String status, long nanos, int lockWaits);
}
