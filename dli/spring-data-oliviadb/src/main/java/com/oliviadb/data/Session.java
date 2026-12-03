// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data;

import com.oliviadb.data.mapping.OliviaDbPersistentEntity;
import com.oliviadb.data.mapping.OliviaDbPersistentProperty;
import com.oliviadb.dli.DliException;
import com.oliviadb.dli.DliProgram;
import com.oliviadb.dli.DliStatus;
import com.oliviadb.dli.Pcb;
import com.oliviadb.dli.SsaList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.dao.InvalidDataAccessApiUsageException;

/**
 * The mapping's state in one scheduled program (one unit of work): what each PCB's position
 * is, the segments read (their bytes as read: the snapshot updates are compared with), and
 * the open cursors.
 *
 * <p>Positions. Every call records who made it ({@link PcbState#owner}) and the segment it
 * returned ({@link PcbState#last}). Children of a segment P are read with
 * {@code GN P*V child}: the V command code keeps the call under P's current occurrence, and
 * each child returned becomes the position (and parentage) for its own children; the
 * collection ends with GE. So nested iteration costs one call per segment and one per
 * collection end. A cursor goes on from the position only when no call since its last one
 * left the subtree of its last segment; otherwise it repositions (a qualified GU to P, then
 * past what it returned) before going on.
 */
final class Session {
    final OliviaDbTemplate t;
    final DliProgram program;
    final boolean readOnly;
    private final Map<Integer, PcbState> pcbs = new HashMap<>();
    final IdentityHashMap<Object, Node> nodes = new IdentityHashMap<>();
    final Map<String, Node> roots = new HashMap<>();
    final Map<Object, RootCursor> pages = new HashMap<>();

    Session(OliviaDbTemplate t, DliProgram program, boolean readOnly) {
        this.t = t;
        this.program = program;
        this.readOnly = readOnly;
    }

    static final class PcbState {
        Object owner;
        Node last;
    }

    /** A segment occurrence read or written in this unit of work. */
    static final class Node {
        final OliviaDbPersistentEntity<?> entity;
        final Node parent;
        final byte[] key;
        int occurrence;
        byte[] bytes;
        final int pcb;
        final Map<String, Children> children = new HashMap<>();

        Node(OliviaDbPersistentEntity<?> entity, Node parent, byte[] key, int occurrence, byte[] bytes, int pcb) {
            this.entity = entity;
            this.parent = parent;
            this.key = key;
            this.occurrence = occurrence;
            this.bytes = bytes;
            this.pcb = pcb;
        }

        Children children(String prop) {
            return children.computeIfAbsent(prop, k -> new Children());
        }

        boolean under(Node ancestor) {
            for (Node n = this; n != null; n = n.parent) {
                if (n == ancestor) {
                    return true;
                }
            }
            return false;
        }

        String describe() {
            StringBuilder b = new StringBuilder();
            for (Node n = this; n != null; n = n.parent) {
                b.insert(
                        0,
                        "/" + n.entity.segmentName() + "(" + HexFormat.of().formatHex(n.key)
                                + (n.occurrence > 1 ? "#" + n.occurrence : "") + ")");
            }
            return b.toString();
        }
    }

    /** The occurrences of one child type under a node, as far as read. */
    static final class Children {
        final List<Node> nodes = new ArrayList<>();
        boolean complete;
        ChildCursor cursor;
    }

    /** Reads the children of one type under a parent occurrence, in hierarchic sequence. */
    static final class ChildCursor {
        final Node parent;
        final OliviaDbPersistentEntity<?> entity;
        final Children into;
        Node last;
        int returned;

        ChildCursor(Node parent, OliviaDbPersistentEntity<?> entity, Children into) {
            this.parent = parent;
            this.entity = entity;
            this.into = into;
        }
    }

    /** Reads the roots a query selects. */
    static final class RootCursor {
        final OliviaDbTemplate.Plan plan;
        final int pcb;
        Node last;
        long returned;
        long delivered;
        boolean done;
        /** A root read ahead (to tell whether there are more) and given back. */
        Node pushed;

        RootCursor(OliviaDbTemplate.Plan plan, int pcb) {
            this.plan = plan;
            this.pcb = pcb;
        }
    }

    void checkOpen() {
        if (program.isEnded()) {
            throw new InvalidDataAccessApiUsageException(
                    "the unit of work that read this aggregate has ended: read its children inside the transaction"
                            + " (or the open Stream) that read it");
        }
    }

    PcbState state(int pcb) {
        return pcbs.computeIfAbsent(pcb, k -> new PcbState());
    }

    Pcb pcb(int n) {
        return program.pcb(n);
    }

    /** One call; the status (blank, GA, GK, GE, GB) or an exception for any other. */
    DliStatus call(int pcb, String func, byte[] io, SsaList ssas, Object owner) {
        checkOpen();
        Pcb p = program.pcb(pcb);
        PcbState st = state(pcb);
        st.owner = owner;
        st.last = null;
        DliStatus s = p.call(func, io, ssas.bytes(program.runtime()));
        if (s.ok()
                || "GA".equals(s.code())
                || "GK".equals(s.code())
                || "GE".equals(s.code())
                || "GB".equals(s.code())) {
            return s;
        }
        throw DliException.of(s, func + " " + describe(ssas) + " on PCB " + pcb + " of " + program.psb());
    }

    private String describe(SsaList ssas) {
        byte[][] b = ssas.bytes(program.runtime());
        StringBuilder s = new StringBuilder();
        for (byte[] x : b) {
            s.append(s.length() > 0 ? " " : "").append(new String(x, program.runtime().charset).trim());
        }
        return s.toString();
    }

    static boolean found(DliStatus s) {
        return s.ok() || "GA".equals(s.code()) || "GK".equals(s.code());
    }

    byte[] io(int pcb) {
        return new byte[Math.max(program.pcb(pcb).ioSize(), 1)];
    }

    /** The SSA for a node's segment, qualified on its key when it has one. */
    SsaList.Op eq = SsaList.Op.EQ;

    SsaList ssa(SsaList s, Node n) {
        SsaList r = s == null ? SsaList.of(n.entity.segmentName()) : s.ssa(n.entity.segmentName());
        OliviaDbPersistentProperty id = n.entity.getIdProperty();
        if (id != null) {
            r.qualify(id.keyFieldName(), eq, n.key);
        }
        return r;
    }

    static List<Node> path(Node n) {
        List<Node> p = new ArrayList<>();
        for (Node x = n; x != null; x = x.parent) {
            p.add(0, x);
        }
        return p;
    }

    static boolean simplePath(Node n) {
        for (Node x = n; x != null; x = x.parent) {
            if (x.occurrence != 1) {
                return false;
            }
        }
        return true;
    }

    /** SSAs qualified on the keys from the root down to n. */
    SsaList pathSsas(Node n) {
        SsaList s = null;
        for (Node x : path(n)) {
            s = ssa(s, x);
        }
        return s;
    }

    /**
     * Make n the PCB's position (and parentage): one qualified GU when every level's key
     * selects its first occurrence, else level by level (GN under the level above with V,
     * once per occurrence). {@code hold}: the last call is a get hold (for REPL or DLET).
     */
    void positionAt(Node n, int pcb, boolean hold, Object owner) {
        byte[] io = io(pcb);
        if (simplePath(n)) {
            DliStatus s = call(pcb, hold ? "GHU" : "GU", io, pathSsas(n), owner);
            if (!found(s)) {
                gone(n, s);
            }
        } else {
            List<Node> p = path(n);
            for (int lv = 0; lv < p.size(); lv++) {
                Node x = p.get(lv);
                for (int o = 1; o <= x.occurrence; o++) {
                    boolean lastCall = lv == p.size() - 1 && o == x.occurrence;
                    String f = lv == 0 && o == 1 ? "GU" : "GN";
                    if (hold && lastCall) {
                        f = "G" + "H" + f.substring(1);
                    }
                    SsaList s = lv == 0
                            ? ssa(null, x)
                            : ssa(SsaList.of(p.get(lv - 1).entity.segmentName()).commands("V"), x);
                    DliStatus st = call(pcb, f, io, s, owner);
                    if (!found(st)) {
                        gone(n, st);
                    }
                }
            }
        }
        state(pcb).last = n;
    }

    private static void gone(Node n, DliStatus s) {
        throw new DataRetrievalFailureException(
                "segment " + n.describe() + " read in this unit of work is no longer there (status " + s.code() + ")");
    }

    /** Whether a cursor that last returned {@code last} can go on from the PCB's position. */
    private boolean continues(PcbState st, Object self, Node last) {
        if (st.owner == self) {
            return true;
        }
        if (st.owner instanceof ChildCursor c) {
            return c.parent.under(last);
        }
        if (st.owner instanceof Node n) {
            return n.under(last);
        }
        return false;
    }

    /** The next child of a cursor, or null at the end of the collection. */
    Node next(ChildCursor c) {
        int pcb = c.parent.pcb;
        PcbState st = state(pcb);
        String seg = c.entity.segmentName();
        SsaList under = SsaList.of(c.parent.entity.segmentName()).commands("V").ssa(seg);
        byte[] io = io(pcb);
        DliStatus s;
        if (c.returned == 0) {
            if (st.last != c.parent) {
                positionAt(c.parent, pcb, false, c);
            }
            s = call(pcb, "GN", io, under, c);
        } else if (continues(st, c, c.last)) {
            s = call(pcb, "GN", io, under, c);
        } else {
            // Reposition: to the parent, then past what this cursor returned.
            positionAt(c.parent, pcb, false, c);
            OliviaDbPersistentProperty id = c.entity.getIdProperty();
            int skip;
            if (id != null) {
                SsaList q = SsaList.of(c.parent.entity.segmentName())
                        .commands("V")
                        .ssa(seg)
                        .qualify(id.keyFieldName(), SsaList.Op.GE, c.last.key);
                s = call(pcb, "GN", io, q, c);
                skip = c.last.occurrence;
                while (found(s) && skip > 0 && Arrays.equals(SegmentCodec.key(c.entity, io), c.last.key)) {
                    skip--;
                    io = io(pcb);
                    s = call(pcb, "GN", io, under, c);
                }
            } else {
                s = call(pcb, "GN", io, under, c);
                for (skip = c.returned; found(s) && skip > 0; skip--) {
                    io = io(pcb);
                    s = call(pcb, "GN", io, under, c);
                }
            }
        }
        if (!found(s)) {
            return null;
        }
        String got = program.pcb(pcb).segmentName();
        if (!got.equals(seg)) {
            throw new DataRetrievalFailureException(
                    "GN under " + c.parent.describe() + " for " + seg + " returned " + got);
        }
        byte[] bytes = Arrays.copyOf(io, c.entity.length());
        byte[] key = SegmentCodec.key(c.entity, bytes);
        int occ = c.last != null && Arrays.equals(c.last.key, key) ? c.last.occurrence + 1 : 1;
        Node n = new Node(c.entity, c.parent, key, occ, bytes, pcb);
        c.last = n;
        c.returned++;
        st.last = n;
        return n;
    }

    /** The next root of a query cursor (after the plan's filter), or null at the end. */
    Node next(RootCursor rc) {
        if (rc.pushed != null) {
            Node n = rc.pushed;
            rc.pushed = null;
            rc.delivered++;
            return n;
        }
        if (rc.done) {
            return null;
        }
        OliviaDbTemplate.Plan plan = rc.plan;
        PcbState st = state(rc.pcb);
        while (true) {
            byte[] io = io(rc.pcb);
            DliStatus s;
            if (rc.returned == 0) {
                s = call(rc.pcb, "GU", io, plan.ssa(), rc);
            } else if (continues(st, rc, rc.last)) {
                s = call(rc.pcb, "GN", io, plan.ssa(), rc);
            } else {
                // Reposition: read the query again up to where the cursor was.
                s = call(rc.pcb, "GU", io, plan.ssa(), rc);
                for (long k = rc.returned; found(s) && k > 0; k--) {
                    io = io(rc.pcb);
                    s = call(rc.pcb, "GN", io, plan.ssa(), rc);
                }
            }
            if (!found(s)) {
                rc.done = true;
                return null;
            }
            rc.returned++;
            byte[] bytes = Arrays.copyOf(io, plan.length());
            Node n = new Node(plan.entity(), null, plan.key(bytes), 1, bytes, rc.pcb);
            rc.last = n;
            st.last = n;
            if (plan.accepts(bytes)) {
                rc.delivered++;
                return n;
            }
        }
    }
}
