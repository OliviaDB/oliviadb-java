// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli;

import java.util.List;

/** A DL/I call that did not succeed, with its status code. Subclasses for the common ones. */
public class DliException extends RuntimeException {
    private final DliStatus status;

    /** Creates a DL/I exception carrying {@code status} and diagnostic {@code message}. */
    public DliException(DliStatus status, String message) {
        super(message);
        this.status = status;
    }

    /** Returns the two-character DL/I status code from the PCB. */
    public DliStatus status() {
        return status;
    }

    /** The exception for a status: GE, GB, II and others. */
    public static DliException of(DliStatus st, String what) {
        String m = what + ": status " + st.code();
        return switch (st.code()) {
            case "GE" -> new SegmentNotFoundException(st, m);
            case "GB" -> new EndOfDatabaseException(st, m);
            case "II" -> new DuplicateSegmentException(st, m);
            default -> new DliException(st, m);
        };
    }

    /** GE: the segment asked for does not exist. */
    public static class SegmentNotFoundException extends DliException {
        /** Creates a {@code GE} segment-not-found exception. */
        public SegmentNotFoundException(DliStatus s, String m) {
            super(s, m);
        }
    }

    /** GB: the end of the database was reached. */
    public static class EndOfDatabaseException extends DliException {
        /** Creates a {@code GB} end-of-database exception. */
        public EndOfDatabaseException(DliStatus s, String m) {
            super(s, m);
        }
    }

    /** II: a segment with this key exists. */
    public static class DuplicateSegmentException extends DliException {
        /** Creates an {@code II} duplicate-segment exception. */
        public DuplicateSegmentException(DliStatus s, String m) {
            super(s, m);
        }
    }

    /**
     * Client mode (C ABI 14): the connection to the DL/I server ended during the call. The unit of work
     * since the last commit point is backed out in the server; after a commit point, {@link
     * OliviaDbSystem#outcome} says whether it committed.
     */
    public static class LostException extends DliException {
        /** Creates a lost-connection exception with diagnostic message {@code m}. */
        public LostException(String m) {
            super(new DliStatus("  "), m);
        }
    }

    /** A call still waited for another program's lock after the configured retries. */
    public static class LockWaitException extends DliException {
        private final transient List<Object> holders;
        private final String unknown;

        /** Creates a lock-wait exception without known lock-holder metadata. */
        public LockWaitException(String m) {
            this(m, null, "who holds the lock is not known");
        }

        LockWaitException(String m, List<Object> holders, String unknown) {
            super(new DliStatus("  "), m);
            this.holders = holders;
            this.unknown = unknown;
        }

        /**
         * Who blocked the call when it was given up: each the {@link DliProgram#owner} of a program,
         * else the program. Empty: nothing blocks it any more, make the call again.
         *
         * @throws IllegalStateException when the holders are not known (client mode), never an empty
         *     list for that
         */
        public List<Object> holders() {
            if (holders == null) {
                throw new IllegalStateException(unknown);
            }
            return holders;
        }
    }

    /** The program ended abnormally (U0778 after ROLL, U0777 as a deadlock victim). */
    public static class DliAbendException extends DliException {
        private final String abend;

        /** Creates an abend exception for the given abend code (e.g. {@code U0777}, {@code U0778}). */
        public DliAbendException(String abend) {
            super(new DliStatus("  "), "the program ended abnormally: " + abend);
            this.abend = abend;
        }

        /** Returns the IMS abend code (for example {@code "U0777"} or {@code "U0778"}). */
        public String abend() {
            return abend;
        }
    }
}
