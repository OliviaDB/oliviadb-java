// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli;

import com.oliviadb.dli.jni.Jni;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The databases of one OliviaDB store directory, with their DBD/PSB definitions.
 *
 * <p><b>Threads.</b> Thread-safe: open one system per store (or one per DL/I server) and share
 * it; it serves programs scheduled on several threads at once, each call holding the system's
 * lock for its duration ({@code oliviadb_dli.h}, "Online use"). Each {@link DliProgram} is used by
 * one thread at a time. Close the system when the application stops, after its programs have
 * ended.
 *
 * {@snippet :
 * import com.oliviadb.dli.DliProgram;
 * import com.oliviadb.dli.OliviaDbSystem;
 * import com.oliviadb.dli.Runtime;
 * import com.oliviadb.dli.SsaList;
 * import java.nio.file.Path;
 * try (OliviaDbSystem sys = OliviaDbSystem.open(Path.of("store"))) {
 *     sys.loadLibrary(Path.of("dli"));
 *     try (DliProgram prog = sys.schedule("PARTPSB", Runtime.ASCII_BE)) {
 *         var ssa = SsaList.of("PART").qualify("PARTNO", SsaList.Op.EQ, "P001");
 *         var path = prog.pcb(1).getUnique(ssa);
 *         System.out.println(path.segment());
 *     }
 * }
 * }
 */
public final class OliviaDbSystem implements AutoCloseable {
    final Jni.Sys handle;
    volatile CallObserver observer;
    private boolean closed;
    /** The programs not yet ended, by their library id, for {@link DliProgram#waitingFor}. */
    final Map<Long, DliProgram> programs = new ConcurrentHashMap<>();

    private OliviaDbSystem(Jni.Sys h) {
        this.handle = h;
    }

    /** Open (or create) the store; {@code sync}: every commit is durable when it returns. */
    public static OliviaDbSystem open(Path dir, boolean sync) {
        Jni.Sys h = Jni.open(dir.toString(), sync ? 1 : 0);
        if (h == null) {
            throw LibraryException.of("oliviadb_open: " + Jni.lastError());
        }
        return new OliviaDbSystem(h);
    }

    /** Opens or creates the store at {@code dir} with durable commits ({@code sync = true}). */
    public static OliviaDbSystem open(Path dir) {
        return open(dir, true);
    }

    /**
     * A system bound to the DL/I server at {@code address} ({@code host:port}, the native protocol over
     * TLS; or {@code unix:/path}): its programs' calls run in the server (client mode, C ABI 14).
     * {@link OliviaDbSystem#open} does the same when {@code OLIVIADB_DLI_SERVER} is set.
     */
    public static OliviaDbSystem connect(String address, ConnectOptions options) {
        Jni.Sys h = Jni.connect(address, options.json());
        if (h == null) {
            throw LibraryException.of("oliviadb_connect: " + Jni.lastError());
        }
        return new OliviaDbSystem(h);
    }

    /** Whether this system is bound to a DL/I server (client mode). */
    public boolean isRemote() {
        return Jni.isRemote(handle) == 1;
    }

    /**
     * Client mode, after a {@link DliException.LostException}: whether the last commit point asked
     * for committed. With several programs ask {@link DliProgram#outcome()}: this one throws
     * rather than choose between two programs' commit points.
     */
    public boolean outcome() {
        int rc = Jni.outcome(handle);
        if (rc == -5) {
            throw new DliException.LostException("outcome: " + Jni.lastError());
        }
        if (rc < 0) {
            throw LibraryException.of("outcome: " + Jni.lastError());
        }
        return rc == 1;
    }

    static void check(int rc, String what) {
        if (rc == -5) {
            throw new DliException.LostException(what + ": " + Jni.lastError());
        }
        if (rc != 0) {
            throw LibraryException.of(what + ": " + Jni.lastError());
        }
    }

    /** Import DBDGEN or PSBGEN source text. */
    public OliviaDbSystem define(String source) {
        check(Jni.define(handle, source), "define");
        return this;
    }

    /** Import every *.dbd and *.psb file of a directory. */
    public OliviaDbSystem loadLibrary(Path dir) {
        check(Jni.loadLibrary(handle, dir.toString()), "load library " + dir);
        return this;
    }

    /** Maps database {@code dbd} to the explicit store directory {@code path}. */
    public OliviaDbSystem mapDatabase(String dbd, Path path) {
        check(Jni.mapDatabase(handle, dbd, path.toString()), "map " + dbd);
        return this;
    }

    /**
     * The data set of a GSAM or HSAM DD name for programs scheduled from now on. {@code dataset}
     * is the name of a data set in the store, not a file path; {@code null} makes the DD a dummy.
     * A DD never set refers to the data set of its own name. Not in client mode.
     */
    public OliviaDbSystem setDd(String dd, String dataset) {
        check(Jni.setDd(handle, dd, dataset), "set DD " + dd);
        return this;
    }

    /**
     * Replace a data set of the store (a GSAM or HSAM input) with these records, each with its
     * own length. Give a fixed-length GSAM database records of its {@code RECORD=} length. Not
     * in client mode.
     */
    public OliviaDbSystem writeDataset(String name, List<byte[]> records) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] r : records) {
            int n = r.length + 4;
            if (n > 0xFFFF) {
                throw new IllegalArgumentException("writeDataset: a record of " + r.length + " bytes is too long");
            }
            // A record descriptor word: the length including it, then two zero bytes.
            out.write(n >> 8);
            out.write(n);
            out.write(0);
            out.write(0);
            out.writeBytes(r);
        }
        check(Jni.datasetWriteV(handle, name, out.toByteArray()), "write data set " + name);
        return this;
    }

    /** The records of a data set of the store (a GSAM output), in order. Not in client mode. */
    public List<byte[]> readDataset(String name) {
        byte[] buf = new byte[0];
        long need;
        // The data set can grow between the two calls: ask again until it fits.
        while ((need = Jni.datasetReadV(handle, name, buf)) > buf.length) {
            buf = new byte[Math.toIntExact(need)];
        }
        if (need < 0) {
            throw LibraryException.of("read data set " + name + ": " + Jni.lastError());
        }
        List<byte[]> records = new ArrayList<>();
        for (int at = 0; at < need; ) {
            int n = ((buf[at] & 0xFF) << 8) | (buf[at + 1] & 0xFF);
            records.add(Arrays.copyOfRange(buf, at + 4, at + n));
            at += n;
        }
        return records;
    }

    /** HALDB partitions as DBRC command text (INIT.DB ... TYPHALDB, INIT.PART ...). */
    public OliviaDbSystem definePartitions(String dbrcText, Runtime rt) {
        if (Jni.definePartitions(handle, dbrcText, rt.code) < 0) {
            throw LibraryException.of("partitions: " + Jni.lastError());
        }
        return this;
    }

    /** HALDB control statements (DD DFSHALDB) for programs scheduled from now on; "" clears. */
    public OliviaDbSystem haldbControl(String text) {
        check(Jni.setHaldbControl(handle, text), "HALDB control statements");
        return this;
    }

    /**
     * OliviaDB's own randomizing module, OLVHASH1, for HDAM and PHDAM databases whose DBD names
     * {@code module} in RMNAME= ({@code "*"}: every module not registered by its own name). A
     * database whose module is registered neither way is refused when first used, naming the
     * module: IMS places roots with the module the DBD names, and another module gives another
     * order of roots (docs: "HDAM and PHDAM root order"). Registering OLVHASH1 is the
     * installation's choice of OliviaDB's order; the data are the same. Native C ABI 15; not in
     * client mode (the server's {@code randomizers} decide there).
     */
    public OliviaDbSystem registerOlvhash1(String module) {
        check(Jni.registerOlvhash1(handle, module), "register OLVHASH1 as " + module);
        return this;
    }

    /** Observe every DL/I call of programs scheduled from this system (null: none). */
    public OliviaDbSystem observe(CallObserver o) {
        this.observer = o;
        return this;
    }

    /** Online region semantics (ROLB backs out and goes on). */
    public OliviaDbSystem online(boolean on) {
        check(Jni.setOnline(handle, on ? 1 : 0), "online");
        return this;
    }

    /** Schedule a program with a PSB. */
    public DliProgram schedule(String psb, Runtime rt) {
        Jni.Prog p = Jni.schedule(handle, psb, rt.code);
        if (p == null) {
            throw LibraryException.of("schedule " + psb + ": " + Jni.lastError());
        }
        return new DliProgram(this, p, rt, psb);
    }

    /**
     * Schedule the program of a DL/I batch step with its BKO= setting and whether its log is
     * on disk (native ABI version 7). Dynamic backout needs both (IMS System Definition, "BKO=
     * parameter for procedures": the default is N, Y applies only with the log on DASD): a
     * ROLB without an I/O area, SETS and ROLS then back out, otherwise they get AL.
     * {@link #schedule} schedules as BKO=N.
     */
    public DliProgram scheduleBatch(String psb, Runtime rt, boolean bko, boolean diskLog) {
        Jni.Prog p = Jni.scheduleBatch(handle, psb, rt.code, bko, diskLog);
        if (p == null) {
            throw LibraryException.of("schedule " + psb + ": " + Jni.lastError());
        }
        return new DliProgram(this, p, rt, psb);
    }

    /** A read-only program seeing the databases as of an OliviaDB version. */
    public DliProgram scheduleAt(String psb, Runtime rt, long version) {
        Jni.Prog p = Jni.scheduleAt(handle, psb, rt.code, version);
        if (p == null) {
            throw LibraryException.of("schedule " + psb + " at " + version + ": " + Jni.lastError());
        }
        return new DliProgram(this, p, rt, psb);
    }

    /**
     * The OliviaDB version that holds database {@code dbd} as it was at source time {@code time}
     * (store clock of an applied change capture log), or empty when no unit was applied that
     * early (the JNI binding returns 0 for none: commit versions start above 0). Only databases fed by change capture have source times.
     */
    public java.util.OptionalLong versionAt(String dbd, long time) {
        long v = Jni.versionAt(handle, dbd, time);
        if (v == -1) {
            throw LibraryException.of("version at " + time + ": " + Jni.lastError());
        }
        return v == 0 ? java.util.OptionalLong.empty() : java.util.OptionalLong.of(v);
    }

    /**
     * Register a layout (its JSON form, {@code spec/schema.md} 4.1, with or without
     * {@code source}) for a node type of database {@code dbd}: its local number in the
     * store's layout registry, the same for the same layout.
     */
    public int registerLayout(String dbd, String json) {
        long n = Jni.registerLayout(handle, dbd, json);
        if (n < 0) {
            throw LibraryException.of("register layout: " + Jni.lastError());
        }
        return (int) n;
    }

    /** Make a registered layout the default of a segment type. */
    public OliviaDbSystem defaultLayout(String dbd, String segment, int number) {
        check(Jni.setSegmentLayout(handle, null, dbd, segment, number), "default layout");
        return this;
    }

    /** Bind a registered layout to the writes of a program (its name, or its PSB name). */
    public OliviaDbSystem bindLayout(String program, String dbd, String segment, int number) {
        check(Jni.setSegmentLayout(handle, program, dbd, segment, number), "bind layout");
        return this;
    }

    /**
     * Write a database as of an OliviaDB version (-1: the latest) to a file as JSON lines, one per
     * database record, each segment decoded by the layout its writer recorded; the segment count.
     */
    public long exportJson(String dbd, long version, java.nio.file.Path file) {
        long n = Jni.exportJson(handle, dbd, version, file.toString());
        if (n < 0) {
            throw LibraryException.of("JSON export of " + dbd + ": " + Jni.lastError());
        }
        return n;
    }

    /** One segment of a whole database: its name and its image, as {@link #replaceRecords} takes them. */
    public record SegmentRecord(String segment, byte[] image) {}

    private long records(String what, String dbd, java.util.List<SegmentRecord> records, Runtime rt, int checkOnly) {
        String[] names = new String[records.size()];
        byte[][] images = new byte[records.size()][];
        for (int i = 0; i < names.length; i++) {
            SegmentRecord r = java.util.Objects.requireNonNull(records.get(i), "record " + i);
            names[i] = java.util.Objects.requireNonNull(r.segment(), "segment name of record " + i);
            images[i] = java.util.Objects.requireNonNull(r.image(), "image of record " + i);
        }
        long n = Jni.replaceRecords(handle, dbd, names, images, rt.code, checkOnly);
        if (n < 0) {
            throw LibraryException.of(what + " " + dbd + ": " + Jni.lastError());
        }
        return n;
    }

    /**
     * Replace the whole content of database {@code dbd} with {@code records} as one unit of work (C
     * ABI 20, {@code oliviadb_replace_records}). The records are the segments in hierarchic sequence:
     * every segment follows its parent, twins are in the order they are given (or by their sequence
     * field), and the keys are the images' sequence fields. They are validated first (segment names,
     * parent types, duplicate keys, secondary index entries) with the database untouched; then the
     * old segments and the index entries they own are removed and the new ones written in one atomic
     * commit. Any error leaves the old content, and a crash leaves the old or the new content,
     * never a mixture. Programs scheduled on the store may go on: their next call sees the new
     * content. {@code rt} says the character set of the images (the null value of index entries).
     * Not in client mode ({@link IllegalStateException}). Returns the number of segments.
     */
    public long replaceRecords(String dbd, java.util.List<SegmentRecord> records, Runtime rt) {
        return records("replace records", dbd, records, rt, 0);
    }

    /** Validate what {@link #replaceRecords} would load, writing nothing: the same errors, else the segment count. */
    public long checkRecords(String dbd, java.util.List<SegmentRecord> records, Runtime rt) {
        return records("check records", dbd, records, rt, 1);
    }

    /**
     * The committed segments of database {@code dbd} in hierarchic sequence (C ABI 20,
     * {@code oliviadb_export_records}): what {@link #replaceRecords} takes, so replacing a database
     * with its own export leaves it as it is. Not in client mode.
     */
    public java.util.List<SegmentRecord> exportRecords(String dbd) {
        Object[] a = Jni.exportRecords(handle, dbd);
        if (a == null) {
            throw LibraryException.of("export records " + dbd + ": " + Jni.lastError());
        }
        java.util.List<SegmentRecord> out = new java.util.ArrayList<>(a.length / 2);
        for (int i = 0; i + 1 < a.length; i += 2) {
            out.add(new SegmentRecord((String) a[i], (byte[]) a[i + 1]));
        }
        return java.util.List.copyOf(out);
    }

    /**
     * Write database {@code dbd} to the unload file {@code file} (C ABI, {@code oliviadb_export}); the
     * file is what {@link #importDatabase} loads. Returns the number of segments. Not in client mode.
     */
    public long exportDatabase(String dbd, java.nio.file.Path file) {
        long n = Jni.exportDatabase(handle, dbd, file.toString());
        if (n < 0) {
            throw LibraryException.of("export of " + dbd + ": " + Jni.lastError());
        }
        return n;
    }

    /**
     * Load the unload file {@code file} into database {@code dbd} ({@code oliviadb_import}); {@code rt}
     * is the character set of the images. Returns the number of segments. Not in client mode.
     */
    public long importDatabase(String dbd, java.nio.file.Path file, Runtime rt) {
        long n = Jni.importDatabase(handle, dbd, file.toString(), rt.code);
        if (n < 0) {
            throw LibraryException.of("import into " + dbd + ": " + Jni.lastError());
        }
        return n;
    }

    /**
     * Load database {@code dbd} from an HD Reorganization Unload data set, records with their RDWs
     * ({@code oliviadb_load_hd_unload}). Needs the Enterprise extension: a library without it fails with
     * an {@link IllegalStateException} that names the call. Returns the number of segments. Not in client mode.
     */
    public long loadHdUnload(String dbd, byte[] data, Runtime rt) {
        long n = Jni.loadHdUnload(handle, dbd, java.util.Objects.requireNonNull(data, "data"), rt.code);
        if (n < 0) {
            throw LibraryException.of("load of HD unload into " + dbd + ": " + Jni.lastError());
        }
        return n;
    }

    /** Whether this node registers layouts (false on a standby or a promoted standby). */
    public OliviaDbSystem layoutRegistration(boolean allowed) {
        check(Jni.setLayoutRegistration(handle, allowed ? 1 : 0), "layout registration");
        return this;
    }

    @Override
    public void close() {
        if (!closed) {
            closed = true;
            Jni.close(handle);
        }
    }
}
