// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.oliviadb.client.internal.Async;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.TreeMap;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.net.ssl.SSLSocketFactory;

/**
 * Client of OliviaDB's native protocol ({@code native-protocol.md} of the specification
 * repository): one long-lived connection (TCP, TLS or a Unix socket) carrying many requests at
 * once. Reads are answered as <b>rows</b>: each node's stored key component and value bytes,
 * described by type descriptors the connection receives once; a field is decoded only when it
 * is read ({@link Node#str}, {@link Node#integer}, {@link Node#decimal}, ...). Writes are
 * acknowledged with the HTTP API's JSON answer; agent memory and state stay on HTTP
 * ({@link OliviaDbClient}).
 *
 * <pre>{@code
 * NativeClient.TlsOptions tls = new NativeClient.TlsOptions().caFile(Path.of("oliviadb-ca.pem"));
 * try (NativeClient db = NativeClient.connectTls("localhost", 7655, tls, "token", apiKey)) {
 *     NativeClient.Rows rows = db.get("Customer/C1", Map.of("tree", "true"));
 *     for (NativeClient.Node n : rows.nodes()) {
 *         NativeClient.Field f = n.desc().field("amount");
 *         if (f != null) System.out.println(n.desc().typeName() + " " + n.decimal(f));
 *     }
 * }
 * }</pre>
 *
 * {@link Rows#toJson} gives a result as the HTTP API's JSON answer (for debugging and the
 * contract tests, which compare the two). Failures throw {@link OliviaDbException} (an error
 * frame: the HTTP status and problem document) or {@link NativeProtocolException}.
 *
 * <h2>Threads and lifecycle</h2>
 *
 * <p><b>Thread-safe.</b> One {@code NativeClient} is one connection that carries many requests
 * at once: any number of threads call it at the same time, each request travels on a stream of
 * its own and its answer comes back on that stream, so answers never cross. Create one per
 * process (per server) and share it, for instance as a singleton bean; do not open one per
 * request. One connection holds up to the server's {@code max_streams}
 * requests in flight (default 1024; one more is answered 429). The server serves one
 * connection's small reads one after another, so a process with many threads that issue small
 * reads in a tight loop can use {@link NativePool}, which spreads requests over a few
 * connections (and connects again after a restart, below).
 *
 * <p><b>Lifecycle.</b> Close it when the application stops ({@link #close}, or
 * try-with-resources); a client that becomes unreachable without being closed is closed when
 * it is garbage-collected. A quiet connection sends PING every 60 seconds
 * ({@link #keepalive(java.time.Duration)}) so that the server's {@code idle_timeout} (300 s by
 * default) does not close it. A connection that ended (server restart, failover, network) is not
 * reconnected by this class: requests on it fail with {@link OliviaDbException} and {@link
 * #isClosed()} is true. {@link NativePool} replaces it by a new connection (to the next node
 * after a failover) and is what a long-lived {@link com.oliviadb.client.dsl.Db} should use. A
 * read can be sent again; for a write whose answer you did not get, read before you write again. Calls block the calling
 * thread (virtual threads are fine). {@link Changes} is read by one thread at a time.
 *
 * {@snippet :
 * import com.oliviadb.client.NativeClient;
 * try (NativeClient client = NativeClient.connectTls(
 *         "localhost", 7655, new NativeClient.TlsOptions(), "token", "dev-key")) {
 *     NativeClient.Ack catalog = client.catalog();
 *     System.out.println(catalog.status);
 * }
 * }
 */
public final class NativeClient implements NativeTransport {
    private static final int HEADER = 10;
    /** The largest offset or length a descriptor gives (spec section 5, "What a client refuses"). */
    private static final long MAX_SIZE = Integer.MAX_VALUE;
    /** {@code max_frame} where READY has not said another (spec section 2). */
    private static final long DEFAULT_MAX_FRAME = 1L << 20;

    private static final int MORE = 0x02;

    private static final int HELLO = 0x01;
    private static final int READY = 0x02;
    private static final int AUTH = 0x03;
    private static final int AUTH_OK = 0x04;
    private static final int REQUEST = 0x10;
    private static final int DESCRIBE = 0x11;
    private static final int ROWS = 0x12;
    private static final int JSON = 0x13;
    private static final int ERROR = 0x14;
    private static final int CHANGE = 0x15;
    private static final int END = 0x16;
    private static final int UNDESCRIBE = 0x17;
    private static final int STARTED = 0x18;
    private static final int CANCEL = 0x20;
    private static final int CREDIT = 0x23;

    /**
     * The credit a change stream is opened with unless the caller says otherwise: the most records
     * the server sends that the reader has not taken (spec {@code sdk-dsl.md} 8).
     */
    public static final int CHANGE_CREDIT = 256;

    /** The client's bound against a server without credit (before 0.6). */
    private static final int CHANGE_BUFFER_WITHOUT_CREDIT = 65_536;

    /** A READY feature of the servers that do credit (0.6.0 and later). */
    private static final String CREDIT_FEATURE = "watch.start-ack";

    private static final JsonNodeFactory F = JsonNodeFactory.instance;

    /** A frame the server sent that this client cannot read (a protocol error). */
    public static final class NativeProtocolException extends RuntimeException {
        NativeProtocolException(String m) {
            super(m);
        }
    }

    /** {@code toJson(false)} of an answer that is not one node: the caller's mistake. */
    private static final class ListingAnswer extends IllegalStateException {
        ListingAnswer(String m) {
            super(m);
        }
    }

    // ---- body fields (spec section 2: big-endian integers, LEB128 varints) ----

    static final class Rd {
        final byte[] b;
        int p;
        final int end;

        Rd(byte[] b, int p, int end) {
            this.b = b;
            this.p = p;
            this.end = end;
        }

        Rd(byte[] b) {
            this(b, 0, b.length);
        }

        int take(int n) {
            if (n < 0 || n > end - p) {
                throw new NativeProtocolException("a frame shorter than its fields");
            }
            int at = p;
            p += n;
            return at;
        }

        int u8() {
            return b[take(1)] & 0xFF;
        }

        int u16() {
            int at = take(2);
            return ((b[at] & 0xFF) << 8) | (b[at + 1] & 0xFF);
        }

        long u32() {
            int at = take(4);
            return ByteBuffer.wrap(b, at, 4).getInt() & 0xFFFFFFFFL;
        }

        long u64() {
            int at = take(8);
            return ByteBuffer.wrap(b, at, 8).getLong();
        }

        long varint() {
            long v = 0;
            for (int i = 0; i < 10; i++) {
                int x = u8();
                v |= ((long) (x & 0x7F)) << (7 * i);
                if ((x & 0x80) == 0) {
                    return v;
                }
            }
            throw new NativeProtocolException("a varint longer than 10 bytes");
        }

        /** A varint that is an offset or a length in a descriptor. */
        int size() {
            long v = varint();
            if (v < 0 || v > MAX_SIZE) {
                throw new NativeProtocolException("an offset or a length of " + Long.toUnsignedString(v));
            }
            return (int) v;
        }

        /** A length-prefixed field: its offset; its length is {@code p - offset} after. */
        int lp() {
            long n = varint();
            if (n < 0 || n > Integer.MAX_VALUE) {
                throw new NativeProtocolException("a frame shorter than its fields");
            }
            return take((int) n);
        }

        byte[] lpBytes() {
            int at = lp();
            byte[] o = new byte[p - at];
            System.arraycopy(b, at, o, 0, o.length);
            return o;
        }

        String str() {
            int at = lp();
            return utf8(b, at, p - at);
        }

        boolean done() {
            return p == end;
        }
    }

    static String utf8(byte[] b, int off, int len) {
        try {
            return StandardCharsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(b, off, len))
                    .toString();
        } catch (CharacterCodingException e) {
            throw new NativeProtocolException("a string that is not UTF-8");
        }
    }

    static void putVarint(java.io.ByteArrayOutputStream o, long v) {
        while (Long.compareUnsigned(v, 0x80) >= 0) {
            o.write((int) (v & 0x7F) | 0x80);
            v >>>= 7;
        }
        o.write((int) v);
    }

    static void putLp(java.io.ByteArrayOutputStream o, byte[] b) {
        putVarint(o, b.length);
        o.write(b, 0, b.length);
    }

    static byte[] frame(int op, int stream, byte[] body) {
        ByteBuffer f = ByteBuffer.allocate(HEADER + body.length);
        f.putInt(HEADER - 4 + body.length)
                .put((byte) op)
                .put((byte) 0)
                .putInt(stream)
                .put(body);
        return f.array();
    }

    // ---- types ----

    /** The kind of a logical type of a field or key part ({@code schema.md} 4.1). */
    public enum Kind {
        /** Fixed- or variable-length UTF-8 string. */
        STRING,
        /** Fixed-length raw byte sequence. */
        BYTES,
        /** Signed or unsigned integer ({@code int8..int64}, {@code uint8..uint64}). */
        INT,
        /** Exact base-10 fixed-scale decimal ({@code decimal(p,s)}). */
        DECIMAL,
        /** Proleptic Gregorian calendar date ({@code date}). */
        DATE,
        /** UTC timestamp in microseconds since the Unix epoch ({@code timestamp}). */
        TIMESTAMP,
        /** Boolean value ({@code bool}). */
        BOOL,
        /** 64-bit IEEE-754 floating-point number ({@code float64}). */
        FLOAT64,
        /** Named enumeration ({@code enum}). */
        ENUM,
        /** Variable-length full-text string ({@code text}). */
        TEXT,
        /** Typed node reference ({@code ref T}). */
        REF
    }

    /** A logical type. */
    public static final class Type {
        /** Logical type category. */
        public final Kind kind;
        /** BYTES: the length. */
        public final int length;
        /** INT: signed. */
        public final boolean signed;
        /** DECIMAL: the scale. */
        public final int scale;
        /** ENUM: members, (name, stored value). */
        public final List<String[]> members;
        /**
         * The type as the descriptor wrote it ({@code string(80)}, {@code decimal(18,2)}, the
         * canonical JSON of an enum or a reference); empty for a type not read from one.
         */
        public final String text;

        Type(Kind kind, int length, boolean signed, int scale, List<String[]> members) {
            this(kind, length, signed, scale, members, "");
        }

        private Type(Kind kind, int length, boolean signed, int scale, List<String[]> members, String text) {
            this.kind = kind;
            this.length = length;
            this.signed = signed;
            this.scale = scale;
            this.members = members;
            this.text = text;
        }

        static Type of(Kind k) {
            return new Type(k, 0, false, 0, List.of());
        }
    }

    static Type parseType(String t) {
        Type x = parseKind(t);
        return new Type(x.kind, x.length, x.signed, x.scale, x.members, t);
    }

    /** A type's whole number from 0 to {@code most}, in digits only. */
    private static long typeNumber(String type, String s, long most) {
        if (!s.matches("[0-9]{1,10}") || Long.parseLong(s) > most) {
            throw new NativeProtocolException("type " + type);
        }
        return Long.parseLong(s);
    }

    private static Type parseKind(String t) {
        try {
            if (t.startsWith("string(")) {
                return Type.of(Kind.STRING);
            } else if (t.startsWith("bytes(") && t.endsWith(")")) {
                return new Type(
                        Kind.BYTES, (int) typeNumber(t, t.substring(6, t.length() - 1), MAX_SIZE), false, 0, List.of());
            } else if (t.startsWith("decimal(") && t.endsWith(")")) {
                String[] p = t.substring(8, t.length() - 1).split(",");
                int s = p.length > 1 ? (int) typeNumber(t, p[1].trim(), 255) : 0;
                return new Type(Kind.DECIMAL, 0, true, s, List.of());
            } else if (t.startsWith("int")) {
                return new Type(Kind.INT, 0, true, 0, List.of());
            } else if (t.startsWith("uint")) {
                return new Type(Kind.INT, 0, false, 0, List.of());
            }
            switch (t) {
                case "date":
                    return Type.of(Kind.DATE);
                case "timestamp":
                    return Type.of(Kind.TIMESTAMP);
                case "bool":
                    return Type.of(Kind.BOOL);
                case "float64":
                    return Type.of(Kind.FLOAT64);
                case "text":
                    return Type.of(Kind.TEXT);
                default:
                    JsonNode v = OliviaDbClient.JSON.readTree(t);
                    if (v != null && v.path("enum").isArray()) {
                        List<String[]> m = new ArrayList<>();
                        for (JsonNode x : v.path("enum")) {
                            m.add(new String[] {
                                x.path("name").asText(""), x.path("value").asText("")
                            });
                        }
                        return new Type(Kind.ENUM, 0, false, 0, m);
                    } else if (v != null && v.has("ref")) {
                        return Type.of(Kind.REF);
                    }
            }
        } catch (IOException | RuntimeException e) {
            // reported below
        }
        throw new NativeProtocolException("type " + t);
    }

    /** A field of a descriptor: where it lies in a node's data and whether the caller sees it. */
    public static final class Field {
        /** Stable schema field number. */
        public final long number;
        /** Schema field name. */
        public final String name;
        /** Logical type metadata for this field. */
        public final Type type;
        /** In the tail ({@code offset} is then the index among the tail fields). */
        public final boolean tail;

        /** Byte offset in the fixed section, or index in the variable-length tail when {@link #tail} is {@code true}. */
        public final int offset;
        /** Byte length in the fixed section (0 for tail fields). */
        public final int length;
        /** Fractional decimal digits for {@link Kind#DECIMAL} fields. */
        public final int scale;
        /** 0 hidden, 1 shown, 2 masked (spec section 5). */
        public final int shown;
        /** A variant case's discriminator and values, when the field belongs to one. */
        final Long caseDisc;

        final List<String> caseValues;

        /**
         * An optional field: the byte of the presence bytes in the fixed area and the bit in it
         * (spec section 5, {@code presence}); -1 for a required field. A set bit means the field has
         * a value.
         */
        int presenceByte = -1;

        int presenceBit;

        Field(
                long number,
                String name,
                Type type,
                boolean tail,
                int offset,
                int length,
                int scale,
                int shown,
                Long caseDisc,
                List<String> caseValues) {
            this.number = number;
            this.name = name;
            this.type = type;
            this.tail = tail;
            this.offset = offset;
            this.length = length;
            this.scale = scale;
            this.shown = shown;
            this.caseDisc = caseDisc;
            this.caseValues = caseValues;
        }

        Field at(int off) {
            return withPresence(new Field(number, name, type, tail, off, length, scale, shown, caseDisc, caseValues));
        }

        private Field withPresence(Field f) {
            f.presenceByte = presenceByte;
            f.presenceBit = presenceBit;
            return f;
        }

        Field inCase(long d, List<String> vals) {
            return withPresence(new Field(number, name, type, tail, offset, length, scale, shown, d, vals));
        }
    }

    /** A key part of a descriptor. */
    public static final class KeyPart {
        /** Key part name as declared in the schema. */
        public final String name;
        /** Logical type of this key part. */
        public final Type type;
        /** {@code true} when sorted in descending order. */
        public final boolean descending;

        KeyPart(String name, Type type, boolean descending) {
            this.name = name;
            this.type = type;
            this.descending = descending;
        }
    }

    /** A type descriptor (spec section 5). */
    public static final class Desc {
        /** Server layout identifier hash. */
        public final String layout;
        /** Slash-separated schema type path (e.g. {@code Customer/Account}). */
        public final String typePath;

        final int bucket;
        final boolean ordinal;
        /** Key parts defining this node's level in key order. */
        public final List<KeyPart> key;

        final int fixed;
        /** Field descriptors visible or known for this layout. */
        public final List<Field> fields;

        final List<Map.Entry<Field, byte[]>> defaults;
        final Map<Integer, String> children;
        /** Fixed string(n) fields outside variant cases, by offset: {offset, n} (spec 6.3). */
        final int[][] strs;

        Desc(
                String layout,
                String typePath,
                int bucket,
                boolean ordinal,
                List<KeyPart> key,
                int fixed,
                List<Field> fields,
                List<Map.Entry<Field, byte[]>> defaults,
                Map<Integer, String> children) {
            this.layout = layout;
            this.typePath = typePath;
            this.bucket = bucket;
            this.ordinal = ordinal;
            this.key = key;
            this.fixed = fixed;
            this.fields = fields;
            this.defaults = defaults;
            this.children = children;
            this.strs = fields.stream()
                    .filter(f -> f.caseDisc == null && !f.tail && f.type.kind == Kind.STRING)
                    .map(f -> new int[] {f.offset, f.length})
                    .sorted((a, b) -> a[0] != b[0] ? Integer.compare(a[0], b[0]) : Integer.compare(a[1], b[1]))
                    .toArray(int[][]::new);
        }

        /** The node type's name (the last segment of its type path). */
        public String typeName() {
            return typePath.substring(typePath.lastIndexOf('/') + 1);
        }

        /** The aggregate's name. */
        public String aggregate() {
            int i = typePath.indexOf('/');
            return i < 0 ? typePath : typePath.substring(0, i);
        }

        /** A field by name (null: none), to read it from nodes of this descriptor. */
        public Field field(String name) {
            for (Field f : fields) {
                if (f.name.equals(name)) {
                    return f;
                }
            }
            return null;
        }
    }

    /**
     * The fields of a writer layout a descriptor of this connection described: {number, name, type
     * text} each, the fixed, variant-case and tail fields (spec native-protocol.md 5); null when
     * none did.
     */
    public List<String[]> layoutFields(String layout) {
        return layouts.get(layout);
    }

    static Field readField(Rd r) {
        long number = r.varint();
        String name = r.str();
        Type t = parseType(r.str());
        boolean tail = r.u8() == 1;
        int offset = r.size();
        int length = r.size();
        int scale = r.u8();
        int shown = r.u8();
        return new Field(number, name, t, tail, offset, length, scale, shown, null, null);
    }

    static Map.Entry<Long, Desc> describe(byte[] body) {
        Rd r = new Rd(body);
        long id = r.varint();
        StringBuilder layout = new StringBuilder("sha256:");
        int h = r.take(32);
        for (int i = 0; i < 32; i++) {
            layout.append(String.format("%02x", body[h + i] & 0xFF));
        }
        r.str();
        String typePath = r.str();
        r.u16();
        int bucket = r.u8();
        boolean ordinal = r.u8() == 1;
        List<KeyPart> key = new ArrayList<>();
        for (long i = r.varint(); i > 0; i--) {
            String n = r.str();
            Type t = parseType(r.str());
            boolean desc = r.u8() == 1;
            String coll = r.str();
            if (!coll.isEmpty() && !"binary".equals(coll)) {
                throw new NativeProtocolException(
                        "key collation " + coll + ": this client reads binary collations only");
            }
            key.add(new KeyPart(n, t, desc));
        }
        int fixed = r.size();
        List<Field> fields = new ArrayList<>();
        for (long i = r.varint(); i > 0; i--) {
            fields.add(readField(r));
        }
        for (long i = r.varint(); i > 0; i--) {
            long d = r.varint();
            List<String> vals = new ArrayList<>();
            for (long j = r.varint(); j > 0; j--) {
                vals.add(r.str());
            }
            for (long j = r.varint(); j > 0; j--) {
                fields.add(readField(r).inCase(d, vals));
            }
        }
        List<Map.Entry<Field, byte[]>> defaults = new ArrayList<>();
        for (long i = r.varint(); i > 0; i--) {
            Field f = readField(r);
            defaults.add(Map.entry(f, r.lpBytes()));
        }
        Map<Integer, String> children = new HashMap<>();
        for (long i = r.varint(); i > 0; i--) {
            int c = r.u16();
            children.put(c, r.str());
        }
        // The optional trailing presence section: a descriptor of a layout without optional fields
        // ends after the children.
        if (r.p < r.end) {
            for (long i = r.varint(); i > 0; i--) {
                long number = r.varint();
                int byteAt = r.size();
                int bit = r.u8();
                if (bit > 7) {
                    throw new NativeProtocolException("presence bit " + bit + " outside 0..8");
                }
                for (Field f : fields) {
                    if (f.number == number) {
                        f.presenceByte = byteAt;
                        f.presenceBit = bit;
                    }
                }
            }
        }
        return Map.entry(
                id, new Desc(layout.toString(), typePath, bucket, ordinal, key, fixed, fields, defaults, children));
    }

    // ---- values ----

    static BigInteger beInt(byte[] b, int off, int len, boolean signed) {
        if (len == 0) {
            return BigInteger.ZERO;
        }
        byte[] x = new byte[len];
        System.arraycopy(b, off, x, 0, len);
        return signed ? new BigInteger(x) : new BigInteger(1, x);
    }

    /** A packed decimal's unscaled value; null when the bytes are not packed decimal. */
    static BigInteger packed(byte[] b, int off, int len) {
        BigInteger v = BigInteger.ZERO;
        for (int i = 0; i < len; i++) {
            int x = b[off + i] & 0xFF;
            int hi = x >> 4;
            int lo = x & 15;
            // More than a 128-bit integer holds: not a decimal.
            if (hi > 9 || v.bitLength() > 127) {
                return null;
            }
            v = v.multiply(BigInteger.TEN).add(BigInteger.valueOf(hi));
            if (i + 1 < len) {
                if (lo > 9) {
                    return null;
                }
                v = v.multiply(BigInteger.TEN).add(BigInteger.valueOf(lo));
            } else {
                switch (lo) {
                    case 0xC:
                    case 0xF:
                    case 0xA:
                    case 0xE:
                        return v;
                    case 0xD:
                    case 0xB:
                        return v.negate();
                    default:
                        return null;
                }
            }
        }
        return null;
    }

    /** A decimal's text with {@code scale} digits after the point. */
    public static String decimalText(BigInteger unscaled, int scale) {
        String digits = unscaled.abs().toString();
        String body;
        if (scale == 0) {
            body = digits;
        } else {
            StringBuilder d = new StringBuilder(digits);
            while (d.length() < scale + 1) {
                d.insert(0, '0');
            }
            body = d.substring(0, d.length() - scale) + "." + d.substring(d.length() - scale);
        }
        return unscaled.signum() < 0 ? "-" + body : body;
    }

    /** {@code YYYY-MM-DD} of days since 1970-01-01. */
    public static String dateText(long days) {
        // The proleptic Gregorian calendar for any day (H. Hinnant, "chrono-Compatible Low-Level
        // Date Algorithms", civil_from_days, as the other clients compute it): LocalDate stops at
        // the years -999999999 and 999999999 and would throw on a value the server may send.
        if (days > Long.MAX_VALUE - 719_468) {
            throw new NativeProtocolException("a date of " + days + " days after 1970-01-01 is out of range");
        }
        long z = days + 719_468;
        long era = Math.floorDiv(z, 146_097);
        long doe = z - era * 146_097;
        long yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
        long doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
        long mp = (5 * doy + 2) / 153;
        long d = doy - (153 * mp + 2) / 5 + 1;
        long m = mp < 10 ? mp + 3 : mp - 9;
        long y = yoe + era * 400 + (m <= 2 ? 1 : 0);
        return String.format("%04d-%02d-%02d", y, m, d);
    }

    /** {@code YYYY-MM-DDTHH:MM:SS.ffffffZ} of microseconds since the epoch. */
    public static String timestampText(long us) {
        long days = Math.floorDiv(us, 86_400_000_000L);
        long rem = Math.floorMod(us, 86_400_000_000L);
        return String.format(
                "%sT%02d:%02d:%02d.%06dZ",
                dateText(days), rem / 3_600_000_000L, rem / 60_000_000L % 60, rem / 1_000_000L % 60, rem % 1_000_000L);
    }

    static JsonNode intJson(BigInteger v) {
        if (v.abs().compareTo(BigInteger.ONE.shiftLeft(53)) >= 0) {
            return F.textNode(v.toString());
        }
        // The node kind Jackson gives the same number when it parses the HTTP answer.
        long x = v.longValue();
        return x == (int) x ? F.numberNode((int) x) : F.numberNode(x);
    }

    static String hex(byte[] b, int off, int len) {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < len; i++) {
            s.append(String.format("%02x", b[off + i] & 0xFF));
        }
        return s.toString();
    }

    static JsonNode doubleJson(double x) {
        return Double.isFinite(x) ? F.numberNode(x) : F.nullNode();
    }

    // ---- nodes ----

    /** One node of a result: its bytes are those of the frame it came in. */
    public static final class Node {
        final Desc desc;
        /** Zero-based tree depth of this node in the response. */
        public final int depth;

        final byte[] buf;
        /** The node's own key component, as stored ({@code path-keys.md}). */
        final int keyOff;

        final int keyLen;
        /** The value as received: layout bytes, with the fixed strings trimmed. */
        final int dataOff;

        final int dataLen;
        /** Per fixed string: {layout offset, n, offset in data, trimmed length}; empty: as is. */
        final int[][] trim;

        final List<Map.Entry<Long, String>> masks;
        /** The granted child listings (a tree read), by type name; null: not given. */
        public final List<String> lists;
        /** LOOKUP: the indexed node's path. */
        public final String hit;
        /** SEARCH: the parent path. */
        public final String parent;
        /** SEARCH: the score. */
        public final Float score;

        Node(
                Desc desc,
                int depth,
                byte[] buf,
                int keyOff,
                int keyLen,
                int dataOff,
                int dataLen,
                int[][] trim,
                List<Map.Entry<Long, String>> masks,
                List<String> lists,
                String hit,
                String parent,
                Float score) {
            this.desc = desc;
            this.depth = depth;
            this.buf = buf;
            this.keyOff = keyOff;
            this.keyLen = keyLen;
            this.dataOff = dataOff;
            this.dataLen = dataLen;
            this.trim = trim;
            this.masks = masks;
            this.lists = lists;
            this.hit = hit;
            this.parent = parent;
            this.score = score;
        }

        /** Returns the {@link Desc} type descriptor used to decode this node. */
        public Desc desc() {
            return desc;
        }

        /** The key component's bytes. */
        public byte[] key() {
            byte[] k = new byte[keyLen];
            System.arraycopy(buf, keyOff, k, 0, keyLen);
            return k;
        }

        /** {offset in buf, length} of a layout range, or null. */
        private int[] span(int off, int len) {
            // Offsets and lengths come from the descriptor: negative or past the data is no span.
            if (off < 0 || len < 0) {
                return null;
            }
            if (trim.length == 0) {
                return (long) off + len <= dataLen ? new int[] {dataOff + off, len} : null;
            }
            for (int[] t : trim) {
                if (t[0] == off && t[1] == len) {
                    return t[2] + t[3] <= dataLen ? new int[] {dataOff + t[2], t[3]} : null;
                }
            }
            Integer at = wireAt(off);
            return at != null && at >= 0 && (long) at + len <= dataLen ? new int[] {dataOff + at, len} : null;
        }

        /** The offset in the data of a layout offset outside the fixed strings. */
        private Integer wireAt(int off) {
            int at = off;
            for (int[] t : trim) {
                if (t[0] + t[1] <= off) {
                    at = off - (t[0] + t[1]) + t[2] + t[3];
                } else if (t[0] < off) {
                    return null;
                }
            }
            return at;
        }

        private List<int[]> tails() {
            List<int[]> out = new ArrayList<>();
            Integer s = wireAt(desc.fixed);
            if (s == null) {
                return out;
            }
            int p = s;
            while (p < dataLen) {
                long n = 0;
                for (int i = 0; i < 10 && p < dataLen; i++) {
                    int x = buf[dataOff + p] & 0xFF;
                    p++;
                    n |= ((long) (x & 0x7F)) << (7 * i);
                    if ((x & 0x80) == 0) {
                        break;
                    }
                }
                // A value that runs past the data (or a length past 2^63) ends the list there.
                long rest = dataLen - p;
                int len = (int) (n < 0 || n > rest ? rest : n);
                out.add(new int[] {dataOff + p, len});
                p += len;
                if (len != n) {
                    break;
                }
            }
            return out;
        }

        private boolean present(Field f) {
            if (f.caseDisc == null) {
                return true;
            }
            for (Field x : desc.fields) {
                if (x.number == f.caseDisc) {
                    int[] s = span(x.offset, x.length);
                    if (s == null) {
                        return false;
                    }
                    String v;
                    try {
                        v = utf8(buf, s[0], s[1]);
                    } catch (NativeProtocolException e) {
                        return false;
                    }
                    return f.caseValues.contains(stripPad(v));
                }
            }
            return false;
        }

        /** An optional field without a value in this node. */
        private boolean absent(Field f) {
            if (f.presenceByte < 0) {
                return false;
            }
            int[] s = span(f.presenceByte, 1);
            return s == null || ((buf[s[0]] >> f.presenceBit) & 1) == 0;
        }

        private int[] bytesOf(Field f) {
            if (f.shown != 1 || !present(f) || absent(f)) {
                return null;
            }
            if (f.tail) {
                List<int[]> t = tails();
                return f.offset < t.size() ? t.get(f.offset) : null;
            }
            return span(f.offset, f.length);
        }

        /**
         * A string, text, enum member or reference field (fixed strings without their padding);
         * a masked field's masked text. Null: hidden, or not in this node's variant case.
         */
        public String str(Field f) {
            if (f.shown == 2) {
                for (Map.Entry<Long, String> m : masks) {
                    if (m.getKey() == f.number) {
                        return m.getValue();
                    }
                }
                return null;
            }
            int[] b = bytesOf(f);
            if (b == null) {
                return null;
            }
            String s;
            try {
                s = utf8(buf, b[0], b[1]);
            } catch (NativeProtocolException e) {
                return null;
            }
            return f.tail ? s : stripPad(s);
        }

        /** An integer field; null when hidden or not an integer. */
        public BigInteger integer(Field f) {
            if (f.type.kind != Kind.INT) {
                return null;
            }
            int[] b = bytesOf(f);
            return b == null ? null : beInt(buf, b[0], b[1], f.type.signed);
        }

        /** A decimal field; null when hidden, not a decimal, or not valid packed decimal. */
        public BigDecimal decimal(Field f) {
            if (f.type.kind != Kind.DECIMAL) {
                return null;
            }
            int[] b = bytesOf(f);
            BigInteger v = b == null ? null : packed(buf, b[0], b[1]);
            return v == null ? null : new BigDecimal(v, f.type.scale);
        }

        /** A timestamp field: microseconds since 1970-01-01T00:00:00Z. */
        public Long timestamp(Field f) {
            if (f.type.kind != Kind.TIMESTAMP) {
                return null;
            }
            int[] b = bytesOf(f);
            return b == null ? null : beInt(buf, b[0], b[1], true).longValue();
        }

        /** A date field: days since 1970-01-01. */
        public Long date(Field f) {
            if (f.type.kind != Kind.DATE) {
                return null;
            }
            int[] b = bytesOf(f);
            return b == null ? null : beInt(buf, b[0], b[1], true).longValue();
        }

        /** A field's value as the HTTP API's JSON shows it; null when not shown. */
        public JsonNode json(Field f) {
            if (f.shown == 2) {
                String s = str(f);
                return s == null ? null : F.textNode(s);
            }
            if (f.shown == 1 && present(f) && absent(f)) {
                return F.nullNode();
            }
            int[] b = bytesOf(f);
            if (b == null) {
                return null;
            }
            switch (f.type.kind) {
                case STRING:
                case TEXT:
                case REF: {
                    String s = str(f);
                    return s == null ? null : F.textNode(s);
                }
                case BYTES:
                    return F.textNode(hex(buf, b[0], b[1]));
                case INT:
                    return intJson(beInt(buf, b[0], b[1], f.type.signed));
                case DECIMAL: {
                    BigInteger v = packed(buf, b[0], b[1]);
                    return v == null ? null : F.textNode(decimalText(v, f.type.scale));
                }
                case DATE:
                    return F.textNode(dateText(beInt(buf, b[0], b[1], true).longValue()));
                case TIMESTAMP:
                    return F.textNode(timestampText(beInt(buf, b[0], b[1], true).longValue()));
                case BOOL:
                    return F.booleanNode(b[1] > 0 && buf[b[0]] == 1);
                case FLOAT64:
                    if (b[1] != 8) {
                        return null;
                    }
                    return doubleJson(ByteBuffer.wrap(buf, b[0], 8).getDouble());
                case ENUM: {
                    String s;
                    try {
                        s = stripPad(utf8(buf, b[0], b[1]));
                    } catch (NativeProtocolException e) {
                        return null;
                    }
                    for (String[] m : f.type.members) {
                        if (m[1].equals(s)) {
                            return F.textNode(m[0]);
                        }
                    }
                    return F.textNode(s);
                }
                default:
                    return null;
            }
        }

        /** The node's key parts, decoded from its component ({@code path-keys.md}, format 2). */
        public List<Object> keyParts() {
            int[] p = {keyOff + 2 + desc.bucket};
            List<Object> out = new ArrayList<>();
            for (KeyPart k : desc.key) {
                out.add(keyPart(buf, keyOff + keyLen, p, k.type, k.descending));
            }
            return out;
        }

        /** The ordinal of a twin, as hexadecimal ({@code ~} in paths); null: none. */
        public String ordinal() {
            if (!desc.ordinal) {
                return null;
            }
            int[] p = {keyOff + 2 + desc.bucket};
            for (KeyPart k : desc.key) {
                keyPart(buf, keyOff + keyLen, p, k.type, k.descending);
            }
            int end = keyOff + keyLen - 1;
            return p[0] <= end ? hex(buf, p[0], end - p[0]) : null;
        }

        /** The node's level as a path segment ({@code key,key~ordinal}, percent-encoded). */
        public String segment() {
            List<Object> parts = keyParts();
            List<String> s = new ArrayList<>();
            for (int i = 0; i < parts.size(); i++) {
                s.add(pct(keyText(desc.key.get(i).type, parts.get(i))));
            }
            String seg = String.join(",", s);
            String o = ordinal();
            return o == null ? seg : seg + "~" + o;
        }

        private ObjectNode keyJson() {
            ObjectNode m = F.objectNode();
            List<Object> parts = keyParts();
            for (int i = 0; i < parts.size(); i++) {
                m.set(desc.key.get(i).name, keyValueJson(desc.key.get(i).type, parts.get(i)));
            }
            String o = ordinal();
            if (o != null) {
                m.put("~", o);
            }
            return m;
        }

        /** The node as the HTTP API's JSON shows it, under {@code parent} ("" for a root). */
        public ObjectNode toJson(String parent, boolean defaults) {
            ObjectNode fields = F.objectNode();
            for (Field f : desc.fields) {
                JsonNode v = json(f);
                if (v != null) {
                    fields.set(f.name, v);
                }
            }
            if (defaults) {
                for (Map.Entry<Field, byte[]> d : desc.defaults) {
                    Field f = d.getKey();
                    byte[] b = d.getValue();
                    if (f.shown == 1) {
                        JsonNode v;
                        if (b.length == 0) {
                            // An empty default of a shown field: it is optional, and absent.
                            v = F.nullNode();
                        } else if (f.tail) {
                            v = F.textNode("");
                        } else {
                            Node n = new Node(
                                    desc, 0, b, 0, 0, 0, b.length, new int[0][], List.of(), null, null, null, null);
                            v = n.json(f.at(0));
                            if (v == null) {
                                v = F.nullNode();
                            }
                        }
                        fields.set(f.name, v);
                    } else if (f.shown == 2) {
                        fields.put(f.name, new String(b, StandardCharsets.UTF_8));
                    }
                }
            }
            String seg = segment();
            String path = parent.isEmpty() ? desc.aggregate() + "/" + seg : parent + "/" + desc.typeName() + "/" + seg;
            ObjectNode v = F.objectNode();
            v.set("fields", fields);
            v.set("key", keyJson());
            v.put("layout", desc.layout);
            v.put("path", path);
            v.put("type", desc.typeName());
            return v;
        }
    }

    static String stripPad(String s) {
        int e = s.length();
        while (e > 0 && s.charAt(e - 1) == ' ') {
            e--;
        }
        return s.substring(0, e);
    }

    static String pct(String s) {
        StringBuilder o = new StringBuilder();
        for (byte c : s.getBytes(StandardCharsets.UTF_8)) {
            int x = c & 0xFF;
            if ((x >= '0' && x <= '9') || (x >= 'a' && x <= 'z') || (x >= 'A' && x <= 'Z') || "-._:".indexOf(x) >= 0) {
                o.append((char) x);
            } else {
                o.append(String.format("%%%02X", x));
            }
        }
        return o.toString();
    }

    static JsonNode keyValueJson(Type t, Object v) {
        if (t.kind == Kind.ENUM && v instanceof String) {
            for (String[] m : t.members) {
                if (m[1].equals(v)) {
                    return F.textNode(m[0]);
                }
            }
            return F.textNode((String) v);
        }
        if (v instanceof BigInteger) {
            BigInteger i = (BigInteger) v;
            switch (t.kind) {
                case DECIMAL:
                    return F.textNode(decimalText(i, t.scale));
                case DATE:
                    return F.textNode(dateText(i.longValue()));
                case TIMESTAMP:
                    return F.textNode(timestampText(i.longValue()));
                default:
                    return intJson(i);
            }
        }
        if (v instanceof Double) {
            return doubleJson((Double) v);
        }
        if (v instanceof Boolean) {
            return F.booleanNode((Boolean) v);
        }
        if (v instanceof byte[]) {
            byte[] b = (byte[]) v;
            return F.textNode(hex(b, 0, b.length));
        }
        return F.textNode(String.valueOf(v));
    }

    static String keyText(Type t, Object v) {
        JsonNode j = keyValueJson(t, v);
        return j.isTextual() ? j.asText() : j.toString();
    }

    /**
     * One key part from a component ({@code path-keys.md}, format 2, "Part encodings"): a
     * BigInteger (integers, decimals unscaled, dates, timestamps), Double, Boolean, byte[] or
     * String.
     */
    static Object keyPart(byte[] b, int end, int[] p, Type t, boolean desc) {
        java.util.function.IntUnaryOperator by = i -> {
            if (i >= end) {
                throw new NativeProtocolException("a key part shorter than its encoding");
            }
            return desc ? ~b[i] & 0xFF : b[i] & 0xFF;
        };
        switch (t.kind) {
            case INT:
            case DECIMAL:
            case DATE:
            case TIMESTAMP: {
                int h = by.applyAsInt(p[0]);
                int n = h >= 0x80 ? h - 0x80 : 0x80 - h;
                if (n > 16) {
                    throw new NativeProtocolException("an integer key part of " + n + " bytes (at most 16)");
                }
                byte[] m = new byte[n];
                for (int i = 0; i < n; i++) {
                    int x = by.applyAsInt(p[0] + 1 + i);
                    m[i] = (byte) (h >= 0x80 ? x : ~x);
                }
                p[0] += 1 + n;
                BigInteger v = h >= 0x80 ? new BigInteger(1, m) : new BigInteger(1, m).negate();
                // A signed 128-bit integer; a date and a timestamp, 64 bits.
                if (v.bitLength() > (t.kind == Kind.DATE || t.kind == Kind.TIMESTAMP ? 63 : 127)) {
                    throw new NativeProtocolException("a key part out of range");
                }
                return v;
            }
            case FLOAT64: {
                long k = 0;
                for (int i = 0; i < 8; i++) {
                    k = (k << 8) | by.applyAsInt(p[0] + i);
                }
                p[0] += 8;
                return Double.longBitsToDouble((k >>> 63) == 1 ? k & ~(1L << 63) : ~k);
            }
            case BOOL: {
                int x = by.applyAsInt(p[0]);
                p[0] += 1;
                return x != 0;
            }
            case BYTES: {
                if (t.length > end - p[0]) {
                    throw new NativeProtocolException("a key part shorter than its encoding");
                }
                byte[] v = new byte[t.length];
                for (int i = 0; i < t.length; i++) {
                    v[i] = (byte) by.applyAsInt(p[0] + i);
                }
                p[0] += t.length;
                return v;
            }
            case STRING:
            case TEXT:
            case ENUM: {
                // Escaped (0x00 as 0x00 0xFF), ended by 0x00 0x01.
                java.io.ByteArrayOutputStream v = new java.io.ByteArrayOutputStream();
                while (true) {
                    int x = by.applyAsInt(p[0]);
                    if (x == 0) {
                        int y = by.applyAsInt(p[0] + 1);
                        p[0] += 2;
                        if (y == 0x01) {
                            break;
                        }
                        v.write(0);
                    } else {
                        v.write(x);
                        p[0] += 1;
                    }
                }
                byte[] s = v.toByteArray();
                return utf8(s, 0, s.length);
            }
            default:
                throw new NativeProtocolException("a reference as a key part");
        }
    }

    /** An entry of a result: a node, or (LOOKUP) a record whose root the profile does not show. */
    public static final class Entry {
        /** The node; null for a path-only entry. */
        public final Node node;
        /** A path-only entry: the record's path and the indexed node's. */
        public final String path;

        /** Path of the indexed node matched by a lookup, or {@code null}. */
        public final String hitPath;

        Entry(Node node, String path, String hitPath) {
            this.node = node;
            this.path = path;
            this.hitPath = hitPath;
        }
    }

    static Entry entry(Rd r, Map<Long, Desc> descs) {
        long id = r.varint();
        if (id == 0) {
            return new Entry(null, r.str(), r.str());
        }
        Desc desc = descs.get(id);
        if (desc == null) {
            throw new NativeProtocolException("descriptor " + id + " not held (protocol error P10)");
        }
        long depthV = r.varint();
        // A depth that does not fit an int cannot have a parent at depth - 1: protocol error
        // P01, as a deeper jump (spec native-protocol.md 6); cast, it would turn negative.
        if (depthV > Integer.MAX_VALUE || depthV < 0) {
            throw new NativeProtocolException(
                    "a node at depth " + Long.toUnsignedString(depthV) + " without a parent (protocol error P01)");
        }
        int depth = (int) depthV;
        int ko = r.lp();
        int kl = r.p - ko;
        int dof = r.lp();
        int dl = r.p - dof;
        int[][] trim = trimmed(desc, r.b, dof, dl);
        int nf = r.u8();
        List<String> lists = null;
        if ((nf & 1) != 0) {
            lists = new ArrayList<>();
            for (long n = r.varint(); n > 0; n--) {
                lists.add(desc.children.getOrDefault(r.u16(), ""));
            }
        }
        List<Map.Entry<Long, String>> masks = new ArrayList<>();
        if ((nf & 2) != 0) {
            for (long n = r.varint(); n > 0; n--) {
                long f = r.varint();
                masks.add(Map.entry(f, r.str()));
            }
        }
        String parent = (nf & 4) != 0 ? r.str() : null;
        Float score = (nf & 8) != 0 ? Float.intBitsToFloat((int) r.u32()) : null;
        String hit = (nf & 16) != 0 ? r.str() : null;
        return new Entry(
                new Node(desc, depth, r.b, ko, kl, dof, dl, trim, masks, lists, hit, parent, score), null, null);
    }

    /** Where a value's trimmed fixed strings are (spec section 6.3). */
    static int[][] trimmed(Desc desc, byte[] b, int off, int len) {
        int[][] out = new int[desc.strs.length][];
        int p = 0;
        int end = 0;
        for (int i = 0; i < desc.strs.length; i++) {
            int o = desc.strs[i][0];
            int n = desc.strs[i][1];
            // The descriptor's fixed strings are in offset order and do not overlap (spec section
            // 6.3); one that starts before the previous one ends cannot be restored.
            if (o < end || n < 0 || o > Integer.MAX_VALUE - n) {
                throw new NativeProtocolException("fixed strings that overlap (protocol error P13)");
            }
            p += o - end;
            long k = 0;
            int j = 0;
            while (true) {
                if (p >= len) {
                    throw new NativeProtocolException("a value that ends before a fixed string (protocol error P13)");
                }
                int x = b[off + p] & 0xFF;
                p++;
                k |= ((long) (x & 0x7F)) << (7 * j);
                j++;
                if ((x & 0x80) == 0) {
                    break;
                }
                if (j == 10) {
                    throw new NativeProtocolException("a varint longer than 10 bytes (protocol error P13)");
                }
            }
            if (k < 0 || k > n) { // k < 0: a ten-byte varint past 2^63
                throw new NativeProtocolException("a trimmed length above the field's (protocol error P13)");
            }
            if (p + k > len) {
                throw new NativeProtocolException("a value that ends inside a fixed string (protocol error P13)");
            }
            out[i] = new int[] {o, n, p, (int) k};
            p += (int) k;
            end = o + n;
        }
        if (len < p + Math.max(0, desc.fixed - end)) {
            throw new NativeProtocolException("a value that ends inside the fixed area (protocol error P13)");
        }
        return out;
    }

    // ---- results ----

    /** A read's answer: its frames as received, nodes read from them on demand. */
    public static final class Rows {
        final List<byte[]> frames = new ArrayList<>();
        final List<Map<Long, Desc>> frameDescs = new ArrayList<>();
        /** The version read at; null: not given. */
        public Long version;
        /** A listing page's {@code after} for the next page. */
        public String next;
        /** The path of the depth-0 nodes' parent. */
        public String base = "";
        /** Asynchronous indexes: applied through this version, and whether caught up. */
        public Long appliedThrough;

        /** Whether an asynchronous index has caught up to the latest commit, or {@code null}. */
        public Boolean caughtUp;
        /** Server-reported token budget count for recall queries, or {@code null}. */
        public Long tokens;

        /**
         * The listings a tree read's {@code each} cut, by canonical path, with the {@code next} that
         * continues each (spec native-protocol.md section 6, "cuts"); empty: nothing was cut.
         */
        public final Map<String, String> cuts = new java.util.LinkedHashMap<>();

        /** {offset where the nodes start, flags}, and the head's fields into this object. */
        int head(byte[] b, boolean last) {
            Rd r = new Rd(b);
            int f = r.u8();
            Long v = (f & 1) != 0 ? r.u64() : null;
            String n = (f & 2) != 0 ? r.str() : null;
            String base = (f & 4) != 0 ? r.str() : null;
            Long a = null;
            Boolean c = null;
            if ((f & 8) != 0) {
                a = r.u64();
                c = r.u8() == 1;
            }
            Long t = (f & 16) != 0 ? r.u64() : null;
            Map<String, String> c2 = new java.util.LinkedHashMap<>();
            if ((f & 32) != 0) {
                long n2 = r.varint();
                for (long i = 0; i < n2; i++) {
                    String listing = r.str();
                    c2.put(listing, r.str());
                }
            }
            if (base != null) {
                this.base = base;
            }
            if (last) {
                cuts.putAll(c2);
                version = v;
                next = n;
                appliedThrough = a;
                caughtUp = c;
                tokens = t;
            }
            return r.p;
        }

        /** Every entry (node, or LOOKUP's path-only entry) in order. */
        public List<Entry> entries() {
            List<Entry> out = new ArrayList<>();
            for (int i = 0; i < frames.size(); i++) {
                byte[] b = frames.get(i);
                Rd r = new Rd(b);
                r.p = skipHead(b);
                while (!r.done()) {
                    out.add(entry(r, frameDescs.get(i)));
                }
            }
            return out;
        }

        private static int skipHead(byte[] b) {
            Rd r = new Rd(b);
            int f = r.u8();
            if ((f & 1) != 0) {
                r.take(8);
            }
            if ((f & 2) != 0) {
                r.lp();
            }
            if ((f & 4) != 0) {
                r.lp();
            }
            if ((f & 8) != 0) {
                r.take(9);
            }
            if ((f & 16) != 0) {
                r.take(8);
            }
            if ((f & 32) != 0) {
                long n = r.varint();
                for (long i = 0; i < n; i++) {
                    r.lp();
                    r.lp();
                }
            }
            return r.p;
        }

        /** The nodes, in order (pre-order for a tree). */
        public List<Node> nodes() {
            List<Node> out = new ArrayList<>();
            for (Entry e : entries()) {
                if (e.node != null) {
                    out.add(e.node);
                }
            }
            return out;
        }

        /** The answer as the HTTP API's JSON for a GET of a node ({@code listing} false) or a listing. */
        public JsonNode toJson(boolean listing) {
            List<String> paths = new ArrayList<>();
            List<ObjectNode> stack = new ArrayList<>();
            List<String> stackType = new ArrayList<>();
            ArrayNode tops = F.arrayNode();
            for (Node n : nodes()) {
                // A node's parent is the nearest earlier node with depth one less (spec
                // native-protocol.md section 6): a deeper jump has no parent, a malformed body.
                if (n.depth < 0 || n.depth > paths.size()) {
                    throw new NativeProtocolException("a node at depth " + n.depth + " without a parent at depth "
                            + (n.depth - 1) + " (protocol error P01)");
                }
                String parent = n.depth == 0 ? (n.parent != null ? n.parent : base) : paths.get(n.depth - 1);
                ObjectNode v = n.toJson(parent, true);
                while (paths.size() > n.depth) {
                    paths.remove(paths.size() - 1);
                }
                paths.add(v.path("path").asText(""));
                while (stack.size() > n.depth) {
                    attach(stack, stackType, tops);
                }
                if (n.lists != null && !n.lists.isEmpty()) {
                    ObjectNode c = F.objectNode();
                    for (String t : n.lists) {
                        c.set(t, F.arrayNode());
                    }
                    v.set("children", c);
                }
                stack.add(v);
                stackType.add(n.desc.typeName());
            }
            while (!stack.isEmpty()) {
                attach(stack, stackType, tops);
            }
            JsonNode ver = version == null ? F.nullNode() : intJson(new BigInteger(Long.toUnsignedString(version)));
            if (listing) {
                ObjectNode o = F.objectNode();
                o.set("next", next == null ? F.nullNode() : F.textNode(next));
                o.set("nodes", tops);
                o.set("version", ver);
                return o;
            }
            // A node read answers with one node and no next page (OliviaDB/oliviadb#952).
            if (tops.size() != 1 || next != null) {
                throw new ListingAnswer("this answer is a listing, not one node: pass true to toJson");
            }
            ObjectNode v = (ObjectNode) tops.get(tops.size() - 1);
            v.set("version", ver);
            if (!cuts.isEmpty()) {
                // The HTTP form: "next": {"<listing path>": "<next>"}, one member per cut listing.
                ObjectNode nx = v.putObject("next");
                cuts.forEach(nx::put);
            }
            return v;
        }

        private static void attach(List<ObjectNode> stack, List<String> types, ArrayNode tops) {
            ObjectNode done = stack.remove(stack.size() - 1);
            String tn = types.remove(types.size() - 1);
            if (stack.isEmpty()) {
                tops.add(done);
                return;
            }
            ObjectNode p = stack.get(stack.size() - 1);
            ObjectNode ch = p.has("children") ? (ObjectNode) p.get("children") : p.putObject("children");
            ArrayNode a = ch.has(tn) ? (ArrayNode) ch.get(tn) : ch.putArray(tn);
            a.add(done);
        }
    }

    // ---- the connection ----

    private static final class Received {
        final int op;
        final int flags;
        final byte[] body;
        final Map<Long, Desc> descs;
        final String closed;

        Received(int op, int flags, byte[] body, Map<Long, Desc> descs, String closed) {
            this.op = op;
            this.flags = flags;
            this.body = body;
            this.descs = descs;
            this.closed = closed;
        }
    }

    private final OutputStream out;
    private final ReentrantLock writeLock = new ReentrantLock();
    private final AutoCloseable conn;
    private final java.util.concurrent.Executor writer = Async.socketWriter();
    private final Map<Integer, Consumer<Received>> streams = new ConcurrentHashMap<>();
    /**
     * The fields of every writer layout a descriptor of this connection described, by layout id:
     * {number, name, type text} each (typed code reads a node of an older layout by them; never
     * dropped, a few hundred bytes per layout).
     */
    private final Map<String, List<String[]>> layouts = new ConcurrentHashMap<>();

    private final AtomicInteger nextStream = new AtomicInteger(3);
    /** The largest frame the server accepts ({@code max_frame} of READY). */
    private final int maxFrame;
    /** From READY: the server sends STARTED first on a change stream ({@code change_started=1}). */
    private final boolean changeStarted;
    /** From READY {@code features}: the server holds a change stream to the credit it was given. */
    private final boolean credit;
    /** From READY {@code features}: the server has transaction handles. */
    private final boolean txnIds;
    /** From READY {@code features}: what {@code GET /v1/capabilities} lists, comma separated. */
    private final String readyFeatures;
    /** What the connection was authenticated with: a pool with a token function compares it. */
    final String credential;
    /** Free slots among the server's {@code max_streams} requests in flight. */
    private final java.util.concurrent.Semaphore slots;
    /** Why the connection ended, once it has. */
    private final AtomicReference<String> closed = new AtomicReference<>();
    /** The keep-alive interval in milliseconds, 0 for none; {@link #wake} is notified on a change. */
    private final AtomicLong keepaliveMs = new AtomicLong(KEEPALIVE.toMillis());

    private final Object wake = new Object();
    private final java.lang.ref.Cleaner.Cleanable cleanable;

    private static final java.lang.ref.Cleaner CLEANER = java.lang.ref.Cleaner.create();

    /**
     * The default keep-alive interval: spec {@code native-protocol.md} section 3, "Clients send
     * PING to keep a quiet connection open"; the server's {@code idle_timeout} is 300 s by default.
     */
    public static final java.time.Duration KEEPALIVE = java.time.Duration.ofSeconds(60);

    private static final int PING = 0x21;

    private NativeClient(InputStream in, OutputStream out, AutoCloseable conn, String scheme, String credential)
            throws IOException {
        this(in, out, conn, scheme, credential, null);
    }

    private NativeClient(
            InputStream in, OutputStream out, AutoCloseable conn, String scheme, String credential, Long deadlineNanos)
            throws IOException {
        this.out = out;
        this.conn = conn;
        long[] limits;
        String[] listed = {""};
        try {
            limits = handshake(in, out, conn, scheme, credential, deadlineNanos, listed);
            // The request reader must not inherit the handshake deadline. Disarm it
            // before starting the reader, which may immediately see EOF and close.
            if (conn instanceof Socket socket) {
                socket.setSoTimeout(0);
            }
        } catch (IOException | RuntimeException e) {
            try {
                conn.close();
            } catch (Exception ignored) {
                // the handshake's failure is the one reported
            }
            throw e;
        }
        this.maxFrame = (int) Math.min(limits[0], Integer.MAX_VALUE);
        this.changeStarted = limits[2] == 1;
        this.credit = limits[3] == 1;
        this.txnIds = limits[4] == 1;
        this.readyFeatures = listed[0];
        this.credential = credential;
        this.slots = new java.util.concurrent.Semaphore((int) Math.min(limits[1], Integer.MAX_VALUE));
        // The threads hold the connection's parts, not this object: a client that becomes
        // unreachable is closed by the cleaner.
        Map<Integer, Consumer<Received>> st = streams;
        Map<String, List<String[]>> lay = layouts;
        AtomicReference<String> cl = closed;
        Object wk = wake;
        long frames = limits[0];
        Thread t = new Thread(() -> readLoop(in, frames, st, lay, cl, conn, wk), "oliviadb-native-reader");
        t.setDaemon(true);
        t.start();
        AtomicLong ka = keepaliveMs;
        var writes = writeLock;
        Thread p = new Thread(() -> keepaliveLoop(out, writes, ka, cl, wk), "oliviadb-native-keepalive");
        p.setDaemon(true);
        p.start();
        this.cleanable = CLEANER.register(this, () -> shut(conn, cl, wk, "the client was garbage-collected"));
    }

    /** The handshake; returns {@code {max_frame, max_streams}} of READY. */
    private static long[] handshake(
            InputStream in,
            OutputStream out,
            AutoCloseable conn,
            String scheme,
            String credential,
            Long deadlineNanos,
            String[] features)
            throws IOException {
        // HELLO and AUTH together (spec section 3), then READY and AUTH_OK.
        java.io.ByteArrayOutputStream hello = new java.io.ByteArrayOutputStream();
        hello.write(new byte[] {0, 1, 0, 1});
        putVarint(hello, 2);
        putLp(hello, "client".getBytes(StandardCharsets.UTF_8));
        putLp(hello, ("oliviadb-java " + version()).getBytes(StandardCharsets.UTF_8));
        // STARTED, the acknowledgement of a change stream with its start (OliviaDB/oliviadb#379).
        putLp(hello, "change_started".getBytes(StandardCharsets.UTF_8));
        putLp(hello, "1".getBytes(StandardCharsets.UTF_8));
        java.io.ByteArrayOutputStream auth = new java.io.ByteArrayOutputStream();
        putLp(auth, scheme.getBytes(StandardCharsets.UTF_8));
        putLp(auth, credential.getBytes(StandardCharsets.UTF_8));
        java.io.ByteArrayOutputStream both = new java.io.ByteArrayOutputStream();
        both.write(frame(HELLO, 1, hello.toByteArray()));
        both.write(frame(AUTH, 1, auth.toByteArray()));
        out.write(both.toByteArray());
        out.flush();
        Socket socket = conn instanceof Socket s ? s : null;
        long[] limits = {1L << 20, 1024, 0, 0, 0};
        for (int want : new int[] {READY, AUTH_OK}) {
            byte[][] f = readFrame(in, limits[0], socket, deadlineNanos);
            if (f == null) {
                throw new IOException("closed during the handshake");
            }
            int o = f[0][0] & 0xFF;
            if (o == ERROR) {
                throw problem(f[1], 4);
            }
            if (o != want) {
                throw new NativeProtocolException(String.format("opcode 0x%02x in the handshake", o));
            }
            if (o == READY) {
                // The stream id, then version u16; server str; max_frame u32; options.
                Rd r = new Rd(f[1]);
                r.p = 4;
                r.u16();
                r.lp();
                limits[0] = r.u32() & 0xFFFFFFFFL;
                long n = r.varint();
                for (long i = 0; i < n; i++) {
                    String k = r.str();
                    String v = r.str();
                    if ("features".equals(k)) {
                        features[0] = v;
                        limits[3] = java.util.Arrays.asList(v.split(",")).contains(CREDIT_FEATURE) ? 1 : 0;
                        limits[4] = java.util.Arrays.asList(v.split(",")).contains(TxnId.CAPABILITY) ? 1 : 0;
                    }
                    if ("change_started".equals(k)) {
                        limits[2] = "1".equals(v) ? 1 : 0;
                    }
                    if ("max_streams".equals(k) && v.matches("[0-9]{1,9}") && Long.parseLong(v) > 0) {
                        limits[1] = Long.parseLong(v);
                    }
                }
            }
        }
        return limits;
    }

    /** Ends the connection: the reason (the first one stays), the socket closed, the threads woken. */
    private static void shut(AutoCloseable conn, AtomicReference<String> closed, Object wake, String why) {
        closed.compareAndSet(null, why);
        try {
            conn.close();
        } catch (Exception e) {
            // closing a closed connection
        }
        synchronized (wake) {
            wake.notifyAll();
        }
    }

    /** The keep-alive: a PING after each interval, until the connection ends. */
    private static void keepaliveLoop(
            OutputStream out, ReentrantLock writeLock, AtomicLong ms, AtomicReference<String> closed, Object wake) {
        byte[] ping = frame(PING, 0, new byte[] {0});
        while (closed.get() == null) {
            long every = ms.get();
            long t0 = System.nanoTime();
            synchronized (wake) {
                try {
                    wake.wait(every);
                } catch (InterruptedException e) {
                    return;
                }
            }
            if (closed.get() != null) {
                return;
            }
            if (every == 0 || ms.get() != every || System.nanoTime() - t0 < every * 1_000_000L) {
                continue; // woken by a new interval (or spuriously): wait again
            }
            try {
                writeFrame(out, writeLock, ping);
            } catch (IOException e) {
                return;
            }
        }
    }

    private static void writeFrame(OutputStream out, ReentrantLock lock, byte[] payload) throws IOException {
        lock.lock();
        try {
            out.write(payload);
            out.flush();
        } finally {
            lock.unlock();
        }
    }

    /**
     * The keep-alive interval: a PING is sent every {@code every} ({@code null} or zero: never).
     * The default, {@link #KEEPALIVE}, suits the server's default {@code idle_timeout} of 300 s;
     * set a shorter one for a server whose {@code idle_timeout_ms} is below 60 s.
     */
    public NativeClient keepalive(java.time.Duration every) {
        keepaliveMs.set(every == null ? 0 : Math.max(1, every.toMillis()));
        synchronized (wake) {
            wake.notifyAll();
        }
        return this;
    }

    /** Whether the connection has ended: no request on it can succeed any more. */
    public boolean isClosed() {
        return closed.get() != null;
    }

    /**
     * Waits until the connection has ended or {@code ms} milliseconds have passed; returns whether
     * it has ended. A server that refuses a request (a connection limit, a node going down) sends the
     * refusal and then closes the connection (native-protocol.md 8: the ERROR is sent first, the
     * connection closes after it), so the refusal can be read before the reader has seen the end.
     */
    boolean awaitClosed(long ms) {
        long until = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(ms);
        synchronized (wake) {
            while (closed.get() == null) {
                long left = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(until - System.nanoTime());
                if (left <= 0) {
                    return false;
                }
                try {
                    wake.wait(left);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return closed.get() != null;
                }
            }
        }
        return true;
    }

    private static String version() {
        String v = NativeClient.class.getPackage().getImplementationVersion();
        return v == null ? "0.7.1" : v;
    }

    /**
     * Connects over plain TCP (the server serves plain text on loopback only, unless configured
     * otherwise) and authenticates with {@code scheme} ({@code token} or {@code bearer}) and the
     * credential the HTTP {@code Authorization} header would carry.
     */
    public static NativeClient connectTcp(String host, int port, String scheme, String credential) {
        return connectTcp(host, port, scheme, credential, CONNECT_TIMEOUT);
    }

    /**
     * The default time the TCP connect and the handshake (TLS, HELLO to AUTH_OK) may take together:
     * 30 s, the request timeout's default. A node that accepts the connection and then says
     * nothing fails the connect after this, so that a pool goes on to the next node.
     */
    public static final java.time.Duration CONNECT_TIMEOUT = java.time.Duration.ofSeconds(30);

    private static int millis(java.time.Duration d) {
        return (int) Math.max(1, Math.min(d.toMillis(), Integer.MAX_VALUE));
    }

    private static int remainingMillis(long deadlineNanos) throws java.net.SocketTimeoutException {
        long leftNanos = deadlineNanos - System.nanoTime();
        if (leftNanos <= 0) {
            throw new java.net.SocketTimeoutException("Read timed out");
        }
        long ms = (leftNanos + 999_999L) / 1_000_000L;
        return (int) Math.min(ms, Integer.MAX_VALUE);
    }

    /** As {@link #connectTcp(String, int, String, String)}, with {@code timeout} bounding the connect and handshake together. */
    public static NativeClient connectTcp(
            String host, int port, String scheme, String credential, java.time.Duration timeout) {
        return connected(() -> openTcp(host, port, scheme, credential, timeout));
    }

    /**
     * A transport or TLS failure of a connect as the client's {@code UnavailableException}: the request did not
     * reach the server; retryable, except a certificate that is not trusted (OliviaDB/oliviadb#941).
     */
    /**
     * As {@link #connectTcp(String, int, String, String)} with the token a function gives, asked once: one connection
     * holds one token and ends with it. {@link NativePool} goes on across tokens.
     */
    public static NativeClient connectTcp(
            String host, int port, String scheme, java.util.function.Supplier<String> credential) {
        return connectTcp(host, port, scheme, credential.get());
    }

    /** As {@link #connectTcp(String, int, String, java.util.function.Supplier)}, over TLS. */
    public static NativeClient connectTls(
            String host, int port, TlsOptions tls, String scheme, java.util.function.Supplier<String> credential) {
        return connectTls(host, port, tls, scheme, credential.get());
    }

    private static NativeClient connected(java.util.function.Supplier<NativeClient> connect) {
        try {
            return connect.get();
        } catch (UncheckedIOException e) {
            throw OliviaDbException.unavailable(e.getMessage(), e.getCause());
        }
    }

    private static NativeClient openTcp(
            String host, int port, String scheme, String credential, java.time.Duration timeout) {
        int timeoutMs = millis(timeout);
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        ClearText.warn(host);
        Socket s = new Socket();
        String step = "";
        try {
            s.connect(new InetSocketAddress(host, port), timeoutMs);
            s.setTcpNoDelay(true);
            step = "handshake: ";
            s.setSoTimeout(remainingMillis(deadline));
            var client = new NativeClient(s.getInputStream(), s.getOutputStream(), s, scheme, credential, deadline);
            client.at = host + ":" + port + ": ";
            return client;
        } catch (IOException | RuntimeException e) {
            closeAfterConnectFailure(s, e);
            if (e instanceof IOException io) {
                throw new UncheckedIOException(host + ":" + port + ": " + step + io.getMessage(), io);
            }
            throw (RuntimeException) e;
        }
    }

    private static void closeAfterConnectFailure(Socket socket, Exception failure) {
        try {
            socket.close();
        } catch (IOException e) {
            failure.addSuppressed(e);
        }
    }

    /** TLS settings of {@link #connectTls(String, int, TlsOptions, String, String)}. */
    public static final class TlsOptions {
        java.nio.file.Path caFile;
        String serverName;

        /** Trust the certificates of this PEM file instead of the JDK's trusted roots. */
        public TlsOptions caFile(java.nio.file.Path pem) {
            this.caFile = pem;
            return this;
        }

        /** The name to verify in the server's certificate, when it is not the host connected to. */
        public TlsOptions serverName(String name) {
            this.serverName = name;
            return this;
        }

        SSLSocketFactory factory() throws java.security.GeneralSecurityException, IOException {
            if (caFile == null) {
                return (SSLSocketFactory) SSLSocketFactory.getDefault();
            }
            return trusting(caFile).getSocketFactory();
        }
    }

    /** A key store with exactly the certificates of a PEM file. */
    static java.security.KeyStore trustStore(java.nio.file.Path caFile)
            throws java.security.GeneralSecurityException, IOException {
        java.security.KeyStore ks = java.security.KeyStore.getInstance(java.security.KeyStore.getDefaultType());
        ks.load(null, null);
        int i = 0;
        try (java.io.InputStream in = java.nio.file.Files.newInputStream(caFile)) {
            for (java.security.cert.Certificate c :
                    java.security.cert.CertificateFactory.getInstance("X.509").generateCertificates(in)) {
                ks.setCertificateEntry("ca" + i++, c);
            }
        }
        if (i == 0) {
            throw new IOException(caFile + ": no certificate");
        }
        return ks;
    }

    /** A TLS context that trusts exactly the certificates of a PEM file. */
    static javax.net.ssl.SSLContext trusting(java.nio.file.Path caFile)
            throws java.security.GeneralSecurityException, IOException {
        java.security.KeyStore ks = trustStore(caFile);
        javax.net.ssl.TrustManagerFactory tmf =
                javax.net.ssl.TrustManagerFactory.getInstance(javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(ks);
        javax.net.ssl.SSLContext ctx = javax.net.ssl.SSLContext.getInstance("TLS");
        ctx.init(null, tmf.getTrustManagers(), null);
        return ctx;
    }

    /**
     * Connects over TLS (spec {@code native-protocol.md} section 1): TLS from the first byte,
     * ALPN {@code oliviadb/1} offered and required, the certificate chain verified against the
     * JDK's trusted roots or {@code tls}'s CA file, and the server name ({@code tls}'s, else
     * {@code host}) verified against the certificate. Then authenticates as {@link #connectTcp}.
     */
    public static NativeClient connectTls(String host, int port, TlsOptions tls, String scheme, String credential) {
        return connectTls(host, port, tls, scheme, credential, CONNECT_TIMEOUT);
    }

    /** As {@link #connectTls(String, int, TlsOptions, String, String)}, with {@code timeout} for the connect and for the handshakes. */
    public static NativeClient connectTls(
            String host, int port, TlsOptions tls, String scheme, String credential, java.time.Duration timeout) {
        SSLSocketFactory factory;
        try {
            factory = tls.factory();
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalArgumentException("TLS: " + e.getMessage(), e);
        } catch (IOException e) {
            // The CA file, not the connection: no retry helps.
            throw new UncheckedIOException(e.getMessage(), e);
        }
        return connectTls(host, port, factory, tls.serverName, scheme, credential, timeout);
    }

    /**
     * Connects over TLS with the given socket factory (for instance an SSLContext's), with the
     * same ALPN and name checks as {@link #connectTls(String, int, TlsOptions, String, String)};
     * {@code serverName} null: {@code host}.
     */
    public static NativeClient connectTls(
            String host, int port, SSLSocketFactory factory, String serverName, String scheme, String credential) {
        return connectTls(host, port, factory, serverName, scheme, credential, CONNECT_TIMEOUT);
    }

    /** As the overload without a timeout, with {@code timeout} bounding the connect and handshakes together. */
    public static NativeClient connectTls(
            String host,
            int port,
            SSLSocketFactory factory,
            String serverName,
            String scheme,
            String credential,
            java.time.Duration timeout) {
        return connected(() -> openTls(host, port, factory, serverName, scheme, credential, timeout));
    }

    private static NativeClient openTls(
            String host,
            int port,
            SSLSocketFactory factory,
            String serverName,
            String scheme,
            String credential,
            java.time.Duration timeout) {
        String name = serverName == null ? host : serverName;
        int timeoutMs = millis(timeout);
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        Socket plain = new Socket();
        String step = "";
        try {
            plain.connect(new InetSocketAddress(host, port), timeoutMs);
            plain.setTcpNoDelay(true);
            step = "handshake: ";
            int left = remainingMillis(deadline);
            plain.setSoTimeout(left);
            javax.net.ssl.SSLSocket s = (javax.net.ssl.SSLSocket) factory.createSocket(plain, name, port, true);
            s.setSoTimeout(left);
            javax.net.ssl.SSLParameters p = s.getSSLParameters();
            p.setEndpointIdentificationAlgorithm("HTTPS");
            p.setApplicationProtocols(new String[] {"oliviadb/1"});
            s.setSSLParameters(p);
            try {
                s.startHandshake();
            } catch (IOException e) {
                throw new UncheckedIOException(host + ":" + port + ": TLS handshake: " + e.getMessage(), e);
            }
            if (!"oliviadb/1".equals(s.getApplicationProtocol())) {
                String got = s.getApplicationProtocol();
                s.close();
                throw new UncheckedIOException(new IOException(host + ":" + port + ": the server selected ALPN "
                        + (got == null || got.isEmpty() ? "none" : got) + ", not oliviadb/1"));
            }
            s.setSoTimeout(remainingMillis(deadline));
            var client = new NativeClient(s.getInputStream(), s.getOutputStream(), s, scheme, credential, deadline);
            client.at = host + ":" + port + ": ";
            return client;
        } catch (IOException | RuntimeException e) {
            closeAfterConnectFailure(plain, e);
            if (e instanceof IOException io) {
                throw new UncheckedIOException(host + ":" + port + ": " + step + io.getMessage(), io);
            }
            throw (RuntimeException) e;
        }
    }

    /** Connects over a Unix socket. */
    public static NativeClient connectUnix(String path, String scheme, String credential) {
        return connected(() -> openUnix(path, scheme, credential));
    }

    private static NativeClient openUnix(String path, String scheme, String credential) {
        try {
            SocketChannel c = SocketChannel.open(StandardProtocolFamily.UNIX);
            c.connect(UnixDomainSocketAddress.of(path));
            return new NativeClient(Channels.newInputStream(c), Channels.newOutputStream(c), c, scheme, credential);
        } catch (IOException e) {
            throw new UncheckedIOException(path + ": " + e.getMessage(), e);
        }
    }

    /**
     * One frame: {{opcode, flags}, stream id followed by the body}; null at the end. A frame longer
     * than the connection accepts is refused at its header (spec section 2, "The length a client
     * accepts"): READY may carry a smaller {@code max_frame} than the default. A CHANGE (two nodes)
     * and the last ROWS frame of a result (a tree read's cut listings) may be four times as long.
     */
    private static byte[][] readFrame(InputStream in, long maxFrame, Socket socket, Long deadlineNanos)
            throws IOException {
        if (socket != null && deadlineNanos != null) {
            socket.setSoTimeout(remainingMillis(deadlineNanos));
        }
        byte[] h = in.readNBytes(4);
        if (h.length == 0) {
            return null;
        }
        if (h.length < 4) {
            throw new IOException("the connection ended inside a frame");
        }
        // A TLS alert where a frame's length belongs: the server speaks TLS.
        if (h[0] == 0x15 && h[1] == 0x03) {
            throw new javax.net.ssl.SSLException("the server answered with a TLS alert: it wants TLS");
        }
        long len = ByteBuffer.wrap(h).getInt() & 0xFFFFFFFFL;
        if (len < 6) {
            throw new IOException("a frame shorter than its header");
        }
        int opcode = in.read();
        if (opcode < 0) {
            throw new IOException("the connection ended inside a frame");
        }
        int flags = in.read();
        if (flags < 0) {
            throw new IOException("the connection ended inside a frame");
        }
        boolean longer = opcode == CHANGE || (opcode == ROWS && (flags & MORE) == 0);
        long most = Math.max(maxFrame, DEFAULT_MAX_FRAME) * (longer ? 4 : 1);
        if (len + 4 > Math.min(most, Integer.MAX_VALUE)) {
            throw new NativeProtocolException(
                    "a frame of " + (len + 4) + " bytes, above max_frame (at most " + most + " here)");
        }
        if (socket != null && deadlineNanos != null) {
            socket.setSoTimeout(remainingMillis(deadlineNanos));
        }
        byte[] f = in.readNBytes((int) len - 2);
        if (f.length < len - 2) {
            throw new IOException("the connection ended inside a frame");
        }
        byte[] rest = new byte[(int) len - 2];
        System.arraycopy(f, 0, rest, 0, rest.length);
        return new byte[][] {{(byte) opcode, (byte) flags}, rest};
    }

    /** The reader: frames to their streams, descriptors kept in arrival order. */
    private static void readLoop(
            InputStream in,
            long maxFrame,
            Map<Integer, Consumer<Received>> streams,
            Map<String, List<String[]>> layouts,
            AtomicReference<String> closed,
            AutoCloseable conn,
            Object wake) {
        Map<Long, Desc> descs = Collections.emptyMap();
        String why;
        try {
            while (true) {
                byte[][] f = readFrame(in, maxFrame, null, null);
                if (f == null) {
                    why = "the server closed the connection";
                    break;
                }
                int o = f[0][0] & 0xFF;
                int flags = f[0][1] & 0xFF;
                int stream = ByteBuffer.wrap(f[1], 0, 4).getInt();
                byte[] body = new byte[f[1].length - 4];
                System.arraycopy(f[1], 4, body, 0, body.length);
                if (o == DESCRIBE) {
                    Map.Entry<Long, Desc> d = describe(body);
                    layouts.computeIfAbsent(
                            d.getValue().layout,
                            k -> d.getValue().fields.stream()
                                    .map(x -> new String[] {Long.toString(x.number), x.name, x.type.text})
                                    .toList());
                    Map<Long, Desc> m = new HashMap<>(descs);
                    m.put(d.getKey(), d.getValue());
                    descs = Collections.unmodifiableMap(m);
                } else if (o == UNDESCRIBE) {
                    Map<Long, Desc> m = new HashMap<>(descs);
                    m.remove(new Rd(body).varint());
                    descs = Collections.unmodifiableMap(m);
                } else {
                    Consumer<Received> receive = streams.get(stream);
                    if (receive != null) {
                        receive.accept(new Received(o, flags, body, descs, null));
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            why = String.valueOf(e.getMessage());
        }
        shut(conn, closed, wake, why);
        String reason = closed.get();
        for (Consumer<Received> receive : streams.values()) {
            receive.accept(new Received(-1, 0, null, null, reason));
        }
    }

    private volatile java.util.function.Supplier<String> traceparent;

    /**
     * A W3C {@code traceparent} (Trace Context 3.2) asked for each request and sent as the
     * request's {@code traceparent} parameter, so that the server's spans are children of the
     * caller's (OliviaDB/oliviadb#111). {@code null} for none; the supplier returning null or
     * throwing sends none for that request. It is called on the thread that makes the request
     * (for an asynchronous one made through a {@link NativePool} that had to connect first,
     * possibly another): give it the current span's context.
     */
    public NativeClient traceparent(java.util.function.Supplier<String> source) {
        this.traceparent = source;
        return this;
    }

    private Map<String, String> traced(Map<String, String> params) {
        var source = traceparent;
        if (source == null) {
            return params;
        }
        String tp = OliviaDbClient.traceparentOf(source);
        if (tp == null) {
            return params;
        }
        var m = new java.util.HashMap<>(params);
        m.put("traceparent", tp);
        return m;
    }

    private int send(int route, String path, Map<String, String> params, byte[] body, BlockingQueue<Received> q) {
        int s = nextStream.getAndAdd(2);
        sendFrame(s, route, path, traced(params), body, q::add, deadline());
        return s;
    }

    private void sendFrame(
            int s,
            int route,
            String path,
            Map<String, String> params,
            byte[] body,
            Consumer<Received> receive,
            long until) {
        java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
        b.write(route);
        putLp(b, path.getBytes(StandardCharsets.UTF_8));
        TreeMap<String, String> m = new TreeMap<>(params);
        putVarint(b, m.size());
        for (Map.Entry<String, String> e : m.entrySet()) {
            putLp(b, e.getKey().getBytes(StandardCharsets.UTF_8));
            putLp(b, e.getValue().getBytes(StandardCharsets.UTF_8));
        }
        putLp(b, body);
        byte[] payload = b.toByteArray();
        // A request the server would refuse as too large is refused here, before anything is
        // sent: nothing was applied, and the connection (shared by every thread) is untouched.
        long size = (long) HEADER + payload.length;
        if (size > maxFrame) {
            throw OliviaDbException.of(
                    413,
                    OliviaDbClient.JSON
                            .createObjectNode()
                            .put("type", "https://olivia-db.com/problems/frame-too-large")
                            .put("title", "frame too large")
                            .put(
                                    "detail",
                                    "the request is " + size + " bytes; the server accepts frames of at most "
                                            + maxFrame + " bytes (max_frame of READY)")
                            .put("retryable", false));
        }
        // At most max_streams requests in flight: wait for a slot (the wait ends with the
        // connection, or with the call's timeout) rather than have the server answer 429.
        try {
            while (closed.get() == null && !slots.tryAcquire(50, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                // waiting for a request in flight to end
                if (until != 0 && System.nanoTime() - until >= 0) {
                    throw notSentInTime("the server's max_streams requests are in flight");
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
        streams.put(s, receive);
        String why = closed.get();
        if (why != null) {
            // The request never left: the connection had ended (or was closed by the caller).
            receive.accept(new Received(-2, 0, null, null, why));
            return;
        }
        try {
            writeRequest(frame(REQUEST, s, payload), until);
        } catch (OliviaDbException e) {
            endStream(s);
            throw e;
        } catch (IOException e) {
            // Part of the frame may have reached the server.
            endStream(s);
            throw lost(at + "the request could not be sent: " + e.getMessage(), mutating(route, params), e);
        }
    }

    /** The {@link System#nanoTime} at which the call of this thread times out; 0: it has no limit. */
    private long deadline() {
        java.time.Duration call = CALL_TIMEOUT.get();
        long ms = call != null ? call.toMillis() : timeoutMs;
        return ms <= 0 ? 0 : System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(ms);
    }

    private OliviaDbException notSentInTime(String why) {
        return OliviaDbException.unavailable(at + "timed out before the request was sent: " + why, null);
    }

    /**
     * Writes a request within the call's time. A request still waiting for another one to be written
     * then is not sent. A write that does not end by then ends the connection, which is the only way
     * to end a blocked socket write.
     */
    private void writeRequest(byte[] frame, long until) throws IOException {
        if (until == 0) {
            writeFrame(out, writeLock, frame);
            return;
        }
        boolean locked;
        try {
            locked = writeLock.tryLock(Math.max(0, until - System.nanoTime()), TimeUnit.NANOSECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
        if (!locked) {
            throw notSentInTime("another request is still being written");
        }
        var written = new CompletableFuture<Void>();
        try {
            AutoCloseable socket = conn;
            AtomicReference<String> end = closed;
            Object woken = wake;
            written.orTimeout(Math.max(1, until - System.nanoTime()), TimeUnit.NANOSECONDS)
                    .whenCompleteAsync(
                            (v, failure) -> {
                                if (failure != null) {
                                    shut(socket, end, woken, "a request could not be written within its timeout");
                                }
                            },
                            Async.SOCKET_IO);
            out.write(frame);
            out.flush();
        } finally {
            written.complete(null);
            writeLock.unlock();
        }
    }

    /** Ends a stream and frees its slot for a request that waits for one. */
    private boolean endStream(int s) {
        if (streams.remove(s) != null) {
            slots.release();
            return true;
        }
        return false;
    }

    /** Whether a request on this route can change data (and so may have been applied when no answer came). */
    private static boolean mutating(int route, Map<String, String> params) {
        return switch (route) {
            case 0x01, 0x02, 0x03, 0x06, 0x09, 0x0a, 0x0b, 0x0d, 0x0e, 0x12, 0x15, 0x16 -> false;
            case 0x08 -> !"GET".equals(params.get("method"));
            default -> true;
        };
    }

    /**
     * The failure of a request that got no answer: for a request that can change data {@link
     * OliviaDbException.OutcomeUnknownException} (it may have been applied: read before you write
     * again), else {@link OliviaDbException.UnavailableException}.
     */
    private static OliviaDbException lost(String why, boolean mutating, Throwable cause) {
        return mutating
                ? OliviaDbException.outcomeUnknown(
                        why + "; the request may have been applied: read before you write again", cause)
                : OliviaDbException.unavailable(why, cause);
    }

    /** What a request that never left (closed connection) fails with: nothing was applied. */
    private static OliviaDbException neverSent(String why) {
        return OliviaDbException.unavailableClosed(
                "the connection is closed: " + why + "; connect again (or use NativePool)", null);
    }

    /** The default time a request waits for its answer; see {@link #timeout(java.time.Duration)}. */
    public static final java.time.Duration TIMEOUT = java.time.Duration.ofSeconds(30);

    private volatile long timeoutMs = TIMEOUT.toMillis();

    /** {@code host:port: } of a TCP connection, the start of the text of a request's failure. */
    private volatile String at = "";

    /** The node's place in the pool's list, so that the pool can go on to the one after it. */
    volatile int node;

    /** Closes the connection once no request is on it: the pool has moved to another node. */
    void closeWhenIdle() {
        if (streams.isEmpty()) {
            close();
        } else if (!isClosed()) {
            CompletableFuture.delayedExecutor(1, TimeUnit.SECONDS).execute(this::closeWhenIdle);
        }
    }

    private static final ThreadLocal<java.time.Duration> CALL_TIMEOUT = new ThreadLocal<>();

    /**
     * How long a request waits for its answer ({@link #TIMEOUT}, 30 s, by default; {@code null} or
     * zero: without a limit). When it passes the request is cancelled on the server's side as far
     * as that is possible and fails with {@link OliviaDbException.OutcomeUnknownException} for a
     * request that can change data (it may have been applied: read before you write again) and
     * with {@link OliviaDbException.UnavailableException} for a read. A change stream ({@link
     * #changes}) waits for its records without limit.
     */
    public NativeClient timeout(java.time.Duration d) {
        timeoutMs = d == null ? 0 : Math.max(0, d.toMillis());
        return this;
    }

    /** Runs {@code call} with {@code d} as the timeout of the requests this thread makes in it. */
    public <T> T withTimeout(java.time.Duration d, java.util.function.Supplier<T> call) {
        java.time.Duration old = CALL_TIMEOUT.get();
        CALL_TIMEOUT.set(d);
        try {
            return call.get();
        } finally {
            if (old == null) {
                CALL_TIMEOUT.remove();
            } else {
                CALL_TIMEOUT.set(old);
            }
        }
    }

    /**
     * The next frame of a request's stream, waiting at most the timeout. A request that waited too
     * long is cancelled and fails as {@link #lost} says; a closed connection likewise.
     */
    private Received await(BlockingQueue<Received> q, int stream, boolean mutating) {
        java.time.Duration call = CALL_TIMEOUT.get();
        long ms = call != null ? call.toMillis() : timeoutMs;
        Received r;
        try {
            r = ms <= 0 ? q.take() : q.poll(ms, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            cancel(stream);
            if (mutating) {
                throw lost(at + "interrupted while waiting for the answer", true, e);
            }
            throw new IllegalStateException(e);
        }
        if (r == null) {
            cancel(stream);
            throw lost(at + "timed out: no answer within " + ms + " ms", mutating, null);
        }
        if (r.op == -2) {
            throw neverSent(at + r.closed);
        }
        if (r.op == -1) {
            throw lost(at + "the connection ended: " + r.closed, mutating, null);
        }
        return r;
    }

    private static Received take(BlockingQueue<Received> q) {
        try {
            return q.take();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** The default time a read waits for a worker: see {@link #busyRetry(java.time.Duration)}. */
    public static final java.time.Duration BUSY_RETRY = java.time.Duration.ofSeconds(10);

    private volatile long busyMs = BUSY_RETRY.toMillis();

    /**
     * How long a read is sent again while the server answers 503 {@code busy} (no worker free; the
     * request was not carried out): {@link #BUSY_RETRY}, 10 s, by default, with a pause of 50 ms
     * growing to 1 s; {@code null} or zero: not at all, the exception is thrown at once. A
     * transaction ({@code Db.txn}) rides out busy the same way (OliviaDB/oliviadb#262).
     *
     * @throws IllegalArgumentException for a negative duration
     */
    public NativeClient busyRetry(java.time.Duration d) {
        if (d != null && d.isNegative()) {
            throw new IllegalArgumentException("busyRetry: a duration that is not negative, not " + d);
        }
        busyMs = d == null ? 0 : d.toMillis();
        return this;
    }

    private <T> T retryBusy(java.util.function.Supplier<T> call) {
        long until = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(busyMs);
        long pause = 50;
        while (true) {
            try {
                return call.get();
            } catch (OliviaDbException e) {
                boolean busy = e.status() == 503
                        && e.retryable()
                        && e.type().substring(e.type().lastIndexOf('/') + 1).equals("busy");
                if (!busy || System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(pause) >= until) {
                    throw e;
                }
            }
            try {
                // From the upper half of the pause: callers refused together do not come back together.
                Thread.sleep(java.util.concurrent.ThreadLocalRandom.current().nextLong(pause / 2, pause + 1));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted while waiting to retry a busy server", interrupted);
            }
            pause = Math.min(pause * 2, 1000);
        }
    }

    private Rows rows(int route, String path, Map<String, String> params, byte[] body) {
        return retryBusy(() -> rowsOnce(route, path, params, body));
    }

    private Rows rowsOnce(int route, String path, Map<String, String> params, byte[] body) {
        BlockingQueue<Received> q = new LinkedBlockingQueue<>();
        int s = send(route, path, params, body, q);
        try {
            Rows rows = new Rows();
            while (true) {
                Received r = await(q, s, false);
                if (r.op == ROWS) {
                    boolean last = (r.flags & MORE) == 0;
                    rows.head(r.body, last);
                    rows.frames.add(r.body);
                    rows.frameDescs.add(r.descs);
                    if (last) {
                        return rows;
                    }
                } else if (r.op == ERROR) {
                    throw problem(r.body, 0);
                } else {
                    throw new NativeProtocolException(String.format("opcode 0x%02x in a result", r.op));
                }
            }
        } finally {
            endStream(s);
        }
    }

    /**
     * Assemble frames on the reader, but decode and complete off it. The writer only submits
     * request frames: it does not wait for replies, so outstanding streams need no waiter threads.
     */
    private <T> CompletableFuture<T> exchange(
            int route,
            String path,
            Map<String, String> params,
            byte[] body,
            boolean rows,
            Function<List<Received>, T> decode) {
        Map<String, String> wire = traced(params);
        var answer = new CompletableFuture<T>();
        var timer = new CompletableFuture<Void>();
        var sent = new CompletableFuture<Boolean>();
        var received = new ArrayList<Received>();
        int stream = nextStream.getAndAdd(2);
        boolean write = mutating(route, params);
        java.time.Duration call = CALL_TIMEOUT.get();
        long ms = call != null ? call.toMillis() : timeoutMs;
        long until = deadline();
        // Waiting for the requests written before this one counts: whoever claims it first decides.
        var claimed = new java.util.concurrent.atomic.AtomicBoolean();
        var queued = new CompletableFuture<Void>();
        if (ms > 0) {
            queued.orTimeout(ms, TimeUnit.MILLISECONDS).whenCompleteAsync((v, failure) -> {
                if (failure != null && claimed.compareAndSet(false, true)) {
                    answer.completeExceptionally(notSentInTime("another request is still being written"));
                }
            });
        }
        Runnable stop = () -> sent.thenAcceptAsync(
                onWire -> {
                    if (onWire && endStream(stream)) {
                        cancel(stream);
                    }
                },
                writer);
        answer.whenComplete((v, failure) -> {
            timer.complete(null);
            if (Async.stopped(failure)) {
                stop.run();
            }
        });
        timer.whenCompleteAsync((v, failure) -> {
            if (failure != null
                    && answer.completeExceptionally(
                            lost(at + "timed out: no answer within " + ms + " ms", write, null))) {
                stop.run();
            }
        });
        writer.execute(() -> {
            if (answer.isDone() || !claimed.compareAndSet(false, true)) {
                queued.complete(null);
                sent.complete(false);
                return;
            }
            queued.complete(null);
            try {
                sendFrame(
                        stream,
                        route,
                        path,
                        wire,
                        body,
                        r -> {
                            List<Received> frames;
                            synchronized (received) {
                                if (r.op == ROWS && rows && (r.flags & MORE) != 0) {
                                    received.add(r);
                                    return;
                                }
                                if (!endStream(stream)) {
                                    return;
                                }
                                received.add(r);
                                frames = List.copyOf(received);
                            }
                            CompletableFuture.runAsync(() -> {
                                if (answer.isDone()) {
                                    return;
                                }
                                try {
                                    if (r.op == -2) {
                                        throw neverSent(at + r.closed);
                                    }
                                    if (r.op == -1) {
                                        throw lost(at + "the connection ended: " + r.closed, write, null);
                                    }
                                    if (r.op == ERROR) {
                                        throw problem(r.body, 0);
                                    }
                                    answer.complete(decode.apply(frames));
                                } catch (RuntimeException e) {
                                    answer.completeExceptionally(e);
                                }
                            });
                        },
                        until);
                sent.complete(true);
                if (ms > 0) {
                    timer.orTimeout(Math.max(1, until - System.nanoTime()), TimeUnit.NANOSECONDS);
                }
            } catch (RuntimeException e) {
                endStream(stream);
                sent.complete(false);
                answer.completeExceptionally(e);
            }
        });
        return answer;
    }

    private CompletableFuture<Rows> rowsAsync(int route, String path, Map<String, String> params, JsonNode body) {
        return exchange(route, path, Map.copyOf(params), bytes(body), true, frames -> {
            Rows rows = new Rows();
            for (Received r : frames) {
                if (r.op != ROWS) {
                    throw new NativeProtocolException(String.format("opcode 0x%02x in a result", r.op));
                }
                rows.head(r.body, (r.flags & MORE) == 0);
                rows.frames.add(r.body);
                rows.frameDescs.add(r.descs);
            }
            return rows;
        });
    }

    private static byte[] bytes(JsonNode body) {
        return body == null ? new byte[0] : body.toString().getBytes(StandardCharsets.UTF_8);
    }

    @Override
    public CompletableFuture<Rows> getAsync(String path, Map<String, String> params) {
        return rowsAsync(0x01, path, params, null);
    }

    @Override
    public CompletableFuture<Rows> lookupAsync(String index, Map<String, String> params) {
        return rowsAsync(0x02, index, params, null);
    }

    @Override
    public CompletableFuture<Rows> searchAsync(String aggregate, JsonNode body) {
        return rowsAsync(0x03, aggregate, Map.of(), body);
    }

    @Override
    public CompletableFuture<Ack> txnAsync(JsonNode body) {
        JsonNode sent;
        try {
            sent = handled(body);
        } catch (OliviaDbException e) {
            return CompletableFuture.failedFuture(e);
        }
        String handle = sent == null ? null : sent.path("txn_id").textValue();
        CompletableFuture<Ack> answer = exchange(0x04, "", Map.of(), bytes(sent), false, frames -> ack(frames.get(0)));
        CompletableFuture<Ack> result = new CompletableFuture<>();
        Async.track(result, answer);
        answer.whenComplete((v, failure) -> {
            if (failure == null) {
                result.complete(v);
            } else {
                result.completeExceptionally(TxnId.carry(Async.cause(failure), handle));
            }
        });
        return result;
    }

    /** {@code GET /v1/aggregates/{path}} (a node, {@code tree=true} with {@code each}, or a listing page). */
    public Rows get(String path, Map<String, String> params) {
        return rows(0x01, path, params, new byte[0]);
    }

    /**
     * {@code GET /v1/aggregates/{path}} or, with {@code lookup}, {@code GET /v1/lookup/{index}},
     * with {@code count=true} in {@code params}: the JSON answer (spec native-protocol.md 4.5, 4.6).
     */
    @Override
    public JsonNode count(boolean lookup, String path, Map<String, String> params) {
        // READY said what this route says (spec native-protocol.md 4.12): nothing is sent.
        if (!lookup && "/v1/capabilities".equals(path)) {
            var answer = JsonNodeFactory.instance.objectNode();
            var list = answer.putArray("features");
            for (String f : readyFeatures.split(",")) {
                if (!f.isEmpty()) {
                    list.add(f);
                }
            }
            return answer;
        }
        return json(lookup ? 0x02 : 0x01, path, params, null).body;
    }

    /** {@code GET /v1/lookup/{index}}. */
    public Rows lookup(String index, Map<String, String> params) {
        return rows(0x02, index, params, new byte[0]);
    }

    /** {@code POST /v1/search/{aggregate}} with the HTTP body. */
    public Rows search(String aggregate, JsonNode body) {
        return rows(0x03, aggregate, Map.of(), body.toString().getBytes(StandardCharsets.UTF_8));
    }

    /**
     * The HTTP route's answer: {@link #status} is always a success (2xx: 200, 201, 202...) and {@link
     * #body} its JSON. A route that fails (a 4xx or 5xx, whether the server sent it as an error frame
     * or as a JSON frame with that status) throws {@link OliviaDbException} instead and never gives
     * an {@code Ack}.
     */
    public static final class Ack {
        /** Successful HTTP-equivalent status code (2xx). */
        public final int status;
        /** Parsed JSON response body. */
        public final JsonNode body;

        Ack(int status, JsonNode body) {
            this.status = status;
            this.body = body;
        }
    }

    private Ack json(int route, String path, Map<String, String> params, JsonNode body) {
        // A read is sent again while the server is busy; a write is the caller's to send again
        // (Db.txn does, as the request was not carried out).
        return mutating(route, params)
                ? jsonOnce(route, path, params, body)
                : retryBusy(() -> jsonOnce(route, path, params, body));
    }

    private Ack jsonOnce(int route, String path, Map<String, String> params, JsonNode body) {
        BlockingQueue<Received> q = new LinkedBlockingQueue<>();
        int s = send(route, path, params, bytes(body), q);
        try {
            return ack(await(q, s, mutating(route, params)));
        } finally {
            endStream(s);
        }
    }

    private static Ack ack(Received r) {
        if (r.op == JSON) {
            Rd d = new Rd(r.body);
            int st = d.u16();
            int at = d.lp();
            JsonNode v;
            try {
                v = OliviaDbClient.JSON.readTree(r.body, at, d.p - at);
            } catch (IOException e) {
                throw new NativeProtocolException(e.getMessage());
            }
            if (st < 200 || st >= 300) {
                throw OliviaDbException.of(st, v);
            }
            return new Ack(st, v);
        } else if (r.op == ERROR) {
            throw problem(r.body, 0);
        }
        throw new NativeProtocolException(String.format("opcode 0x%02x for a JSON response", r.op));
    }

    /**
     * {@code POST /v1/txn}: the status and answer of a transaction that was applied. A refusal (409
     * {@code idempotency-conflict}, 412 {@code condition-failed}, 403, 422 and the like) is thrown as an
     * {@link OliviaDbException} carrying the status and the problem document, not returned.
     */
    public Ack txn(JsonNode body) {
        JsonNode sent = handled(body);
        String handle = sent == null ? null : sent.path("txn_id").textValue();
        try {
            return json(0x04, "", Map.of(), sent);
        } catch (OliviaDbException e) {
            throw (OliviaDbException) TxnId.carry(e, handle);
        }
    }

    /** The body with a fresh handle when it takes one; a handle given to a server without them is refused. */
    private JsonNode handled(JsonNode body) {
        if (body == null) {
            return body;
        }
        if (body.has("txn_id") && !txnIds) {
            throw TxnId.none();
        }
        if (!txnIds || !TxnId.wants(body)) {
            return body;
        }
        com.fasterxml.jackson.databind.node.ObjectNode sent = body.deepCopy();
        return sent.put("txn_id", TxnId.forBody(body));
    }

    /**
     * What became of the write with this handle (spec native-protocol.md 4.15): {@code state} {@code
     * committed}, {@code refused} or {@code never}. {@code never} closes the handle: a first request still on
     * its way is then refused. A retryable conflict ({@code in-progress}), a 503 or a 504 is no outcome: ask
     * again.
     */
    public JsonNode outcome(String txnId) {
        return txn(OliviaDbClient.JSON.createObjectNode().put("lookup", true).put("txn_id", txnId)).body;
    }

    /**
     * The data catalog (route {@code 0x16 CATALOG}, spec {@code native-protocol.md} 5): the document of {@code GET
     * /v1/data/catalog}. A server without the capability {@code catalog.native} is not asked.
     */
    @Override
    public Ack catalog() {
        if (!java.util.Arrays.asList(readyFeatures.split(",")).contains("catalog.native")) {
            throw new UnsupportedOperationException("the server lacks catalog.native: read the data catalog over HTTP");
        }
        return json(0x16, "", Map.of(), null);
    }

    /**
     * {@code POST /v1/aggregates:batchGet} (route {@code 0x12 BATCH_GET}): several nodes in one
     * snapshot. A read: it is not a write, so a lost connection does not make its outcome unknown.
     */
    public Ack batchGet(JsonNode body) {
        return json(0x12, "", Map.of(), body);
    }

    /** {@code POST /v1/vector-search/{index}} (route {@code 0x09 VECTOR_SEARCH}, spec native-protocol.md 4.1). */
    public Ack vectorSearch(String index, JsonNode body) {
        return json(0x09, index, Map.of(), body);
    }

    /** {@code POST}, {@code PATCH} or {@code DELETE /v1/aggregates/{path}}. */
    public Ack write(String method, String path, JsonNode body) {
        return writeHandled(method, path, body, txnIds ? TxnId.create(path) : null);
    }

    /** A {@link #write} under a transaction handle the caller made (parameter {@code txn-id}). */
    @Override
    public Ack writeHandled(String method, String path, JsonNode body, String txnId) {
        if (txnId == null) {
            return json(0x05, path, Map.of("method", method), body);
        }
        if (!txnIds) {
            throw TxnId.none();
        }
        try {
            return json(0x05, path, Map.of("method", method, "txn-id", txnId), body);
        } catch (OliviaDbException e) {
            throw (OliviaDbException) TxnId.carry(e, txnId);
        }
    }

    /** A {@link #write} under an idempotency key (parameter {@code idempotency-key}). */
    @Override
    public Ack write(String method, String path, JsonNode body, String key) {
        return json(0x05, path, Map.of("method", method, "idempotency-key", key), body);
    }

    /**
     * A proposals route ({@code 0x08}, core {@code docs/proposals.md}): {@code path} is what
     * follows {@code /v1/proposals} (empty, {@code {id}} or {@code {id}/approve|reject|withdraw}),
     * {@code method} GET or POST, {@code params} the listing's {@code status}, {@code limit},
     * {@code after}.
     */
    public Ack proposal(String method, String path, Map<String, String> params, JsonNode body) {
        Map<String, String> p = new java.util.LinkedHashMap<>();
        p.put("method", method);
        p.putAll(params);
        return json(0x08, path, p, body);
    }

    /** Propose a change set ({@code POST /v1/proposals}); {@code expiresIn} may be null. Returns the pending proposal. */
    public JsonNode proposalSubmit(String reason, JsonNode ops, String expiresIn) {
        com.fasterxml.jackson.databind.node.ObjectNode b = OliviaDbClient.JSON.createObjectNode();
        b.put("reason", reason);
        b.set("ops", ops);
        if (expiresIn != null) {
            b.put("expires_in", expiresIn);
        }
        return proposal("POST", "", Map.of(), b).body;
    }

    /** {@code GET /v1/proposals}: {@code proposals} and {@code next}, oldest first; a null argument is left out. */
    public JsonNode proposals(String status, Integer limit, String after) {
        Map<String, String> q = new java.util.LinkedHashMap<>();
        if (status != null) {
            q.put("status", status);
        }
        if (limit != null) {
            q.put("limit", String.valueOf(limit));
        }
        if (after != null) {
            q.put("after", after);
        }
        return proposal("GET", "", q, OliviaDbClient.JSON.createObjectNode()).body;
    }

    /** {@code GET /v1/proposals/{id}}: the operations as differences under the caller's profile. */
    public JsonNode getProposal(String id) {
        return proposal("GET", id, Map.of(), OliviaDbClient.JSON.createObjectNode()).body;
    }

    private JsonNode decide(String id, String action, String reason) {
        return proposal(
                        "POST",
                        id + "/" + action,
                        Map.of(),
                        OliviaDbClient.JSON.createObjectNode().put("reason", reason))
                .body;
    }

    /** Apply a pending proposal as one transaction; a changed record is 409 {@code proposal-stale}. */
    public JsonNode approveProposal(String id, String reason) {
        return decide(id, "approve", reason);
    }

    /** Reject a pending proposal; the reason is required. */
    public JsonNode rejectProposal(String id, String reason) {
        return decide(id, "reject", reason);
    }

    /** The author takes a pending proposal back. */
    public JsonNode withdrawProposal(String id, String reason) {
        return decide(id, "withdraw", reason);
    }

    /**
     * {@code GET /v1/find/{type}}: ask a node type (its path, {@code Customer/Card}) by the value of the fields
     * {@code by}; the server chooses the index (no synchronous index of the type that starts with those fields: 422
     * {@code no-index}, never a scan). The status and the JSON of a lookup, whose {@code index} names the index used;
     * {@code params} are those of {@link #lookup} ({@code limit}, {@code after}, {@code from}, {@code to},
     * {@code prefix}, {@code count}).
     */
    public Ack find(String type, List<String> by, List<String> key, Map<String, String> params) {
        return json(0x15, type, findParams(by, key, params), null);
    }

    /** {@link #find} without waiting for the answer (a read: sent again while the server is busy as any read). */
    public CompletableFuture<Ack> findAsync(
            String type, List<String> by, List<String> key, Map<String, String> params) {
        Map<String, String> q;
        try {
            q = findParams(by, key, params);
        } catch (IllegalArgumentException e) {
            return CompletableFuture.failedFuture(e);
        }
        return exchange(0x15, type, q, new byte[0], false, frames -> ack(frames.get(0)));
    }

    private static Map<String, String> findParams(List<String> by, List<String> key, Map<String, String> params) {
        if (by.isEmpty() || by.size() != key.size()) {
            throw new IllegalArgumentException("find: one value in key for each field in by");
        }
        var q = new java.util.TreeMap<>(params);
        q.put("by", String.join(",", by));
        q.put(
                "key",
                key.stream()
                        .map(k -> java.net.URLEncoder.encode(k, StandardCharsets.UTF_8)
                                .replace("+", "%20"))
                        .collect(java.util.stream.Collectors.joining(",")));
        return q;
    }

    /** The numbered fields of a registered writer layout (read scope). */
    public Ack layoutGet(String id) {
        return json(0x0a, id, Map.of(), null);
    }

    /** List registered layouts (admin). */
    public Ack adminLayouts() {
        return adminLayouts("");
    }

    /** Retrieve a registered layout and its sources by id (admin). */
    public Ack adminLayouts(String id) {
        return json(0x0b, id, Map.of(), null);
    }

    /**
     * Irreversibly erase an aggregate subject (admin). It needs the confirmation of another principal
     * with the admin scope: this call answers status 202 with {@code input_required} and a {@code
     * request_state}; after the other principal confirmed at the URL, call {@link #aggEraseSubject(String,
     * String, String)} with that state.
     */
    public Ack aggEraseSubject(String aggregate, String subject) {
        return aggEraseSubject(aggregate, subject, null);
    }

    /** The erasure confirmed by another admin principal: the {@code request_state} of the first call. */
    public Ack aggEraseSubject(String aggregate, String subject, String requestState) {
        var body = OliviaDbClient.JSON
                .createObjectNode()
                .put("aggregate", aggregate)
                .put("subject", subject);
        if (requestState != null) {
            body.put("request_state", requestState);
        }
        return json(0x0c, "", Map.of(), body);
    }

    /** The operator report (stats or check; admin). */
    public Ack adminReport(String which) {
        int route = switch (which) {
            case "stats" -> 0x0d;
            case "check" -> 0x0e;
            default -> throw new IllegalArgumentException("the reports are stats and check");
        };
        return json(route, "", Map.of(), null);
    }

    /** Compact deleted recall-index entries out of the live files (admin). */
    public Ack memoryIndexPurge() {
        return json(0x0f, "", Map.of(), OliviaDbClient.JSON.createObjectNode());
    }

    /** Sends CANCEL off the caller's thread: a caller whose time is up does not wait behind a write. */
    private void cancel(int stream) {
        var to = out;
        var lock = writeLock;
        byte[] cancel = frame(CANCEL, 0, ByteBuffer.allocate(4).putInt(stream).array());
        Async.SOCKET_IO.execute(() -> {
            try {
                writeFrame(to, lock, cancel);
            } catch (IOException e) {
                // the connection is gone; nothing to cancel
            }
        });
    }

    /**
     * The change stream of native aggregates under {@code paths}, from a position ({@code start},
     * {@code now} or a record's), until the returned {@link Changes} is closed. It returns when the
     * server has fixed the stream's start ({@code STARTED}): {@link Changes#startPosition()} is that
     * position, and a write made after this returns is on the stream. A server older than 0.6 sends
     * no acknowledgement: the start is then unconfirmed and was fixed when the server first read the
     * log, so a write made right after may fall before it.
     */
    public Changes changes(List<String> paths, String from) {
        return changes(paths, from, CHANGE_CREDIT);
    }

    /**
     * As {@link #changes(List, String)}, holding at most {@code buffer} records that have not been
     * taken: the server is given that credit and sends no more until records are taken (spec {@code
     * sdk-dsl.md} 8), ending a stream that takes nothing for its {@code credit_timeout_ms} with 503
     * {@code stream-paused}. A server older than 0.6 does no credit: the client then keeps at most
     * 65,536 frames and fails with 503 {@code change-buffer-full}. This stream is not resumed; the
     * typed one ({@code watch(...).stream()}) is.
     */
    @Override
    public Changes changes(List<String> paths, String from, int buffer) {
        if (buffer < 1) {
            throw new IllegalArgumentException("change buffer must be positive");
        }
        BlockingQueue<Received> q = new LinkedBlockingQueue<>();
        var params = new java.util.HashMap<>(Map.of("path", String.join(" ", paths), "from", from));
        if (credit) {
            params.put("credit", Integer.toString(buffer));
        }
        int s = nextStream.getAndAdd(2);
        AtomicBoolean overflowed = new AtomicBoolean();
        sendFrame(
                s,
                0x06,
                "",
                traced(params),
                new byte[0],
                frame -> {
                    if (overflowed.get()) {
                        return;
                    }
                    if (!credit && frame.closed == null && q.size() >= CHANGE_BUFFER_WITHOUT_CREDIT) {
                        overflowed.set(true);
                        q.add(bufferFull());
                        writer.execute(() -> cancel(s));
                        return;
                    }
                    q.add(frame);
                },
                deadline());
        String start = null;
        if (changeStarted) {
            // The server fixes the start before it answers: a write made after this returns is on
            // the stream (spec native-protocol.md 4, "Starting a change stream").
            Received r = take(q);
            if (r.closed != null) {
                endStream(s);
                throw OliviaDbException.unavailable(r.closed, new IOException(r.closed));
            }
            if (r.op != STARTED) {
                endStream(s);
                if (r.op == ERROR) {
                    throw problem(r.body, 0);
                }
                throw new NativeProtocolException(String.format("opcode 0x%02x before STARTED", r.op));
            }
            start = new Rd(r.body, 0, r.body.length).str();
        }
        return new Changes(this, s, q, start, credit ? buffer : 0);
    }

    /** The ERROR frame of a stream that outran the client's bound. */
    private static Received bufferFull() {
        java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
        b.write(503 >> 8);
        b.write(503 & 0xFF);
        String problem = "{\"type\":\"https://olivia-db.com/problems/change-buffer-full\",\"status\":503,"
                + "\"retryable\":false,\"detail\":\"change buffer full (" + CHANGE_BUFFER_WITHOUT_CREDIT
                + " frames not taken): open the stream again from the position of the last change taken\"}";
        putLp(b, problem.getBytes(StandardCharsets.UTF_8));
        return new Received(ERROR, 0, b.toByteArray(), Map.of(), null);
    }

    /** CREDIT: the server may send {@code n} more records on change stream {@code stream}. */
    private void grant(int stream, int n) {
        java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
        putVarint(b, n);
        try {
            writeFrame(out, writeLock, frame(CREDIT, stream, b.toByteArray()));
        } catch (IOException e) {
            // the connection is gone; the reader of the stream is told
        }
    }

    /** Default maximum number of queued change frames per Flow subscription. */
    public static final int CHANGE_BUFFER = 256;

    /** A cold change publisher; each subscription opens its own native stream. */
    public java.util.concurrent.Flow.Publisher<Change> changesPublisher(List<String> paths, String from) {
        return changesPublisher(paths, from, CHANGE_BUFFER, Function.identity());
    }

    @Override
    public <T> java.util.concurrent.Flow.Publisher<T> changesPublisher(
            List<String> paths, String from, int capacity, Function<Change, T> decode) {
        return watchPublisher(paths, from, capacity, decode, () -> CompletableFuture.completedFuture(this));
    }

    static <T> java.util.concurrent.Flow.Publisher<T> watchPublisher(
            List<String> paths,
            String from,
            int capacity,
            Function<Change, T> decode,
            java.util.function.Supplier<CompletableFuture<NativeClient>> connection) {
        if (capacity < 1) {
            throw new IllegalArgumentException("change buffer capacity must be positive");
        }
        var params = Map.of("path", String.join(" ", paths), "from", from, "credit", Integer.toString(capacity));
        java.util.Objects.requireNonNull(decode);
        return subscriber -> {
            java.util.Objects.requireNonNull(subscriber);
            var watch = new WatchSubscription<>(subscriber, decode, capacity);
            try {
                subscriber.onSubscribe(watch);
            } catch (Throwable subscriberFailure) {
                watch.cancel();
                return;
            }
            if (watch.activate()) {
                connection.get().whenComplete((client, failure) -> {
                    if (failure != null) {
                        watch.fail(Async.cause(failure));
                    } else {
                        client.openWatch(params, watch);
                    }
                });
            }
        };
    }

    private void openWatch(Map<String, String> wanted, WatchSubscription<?> watch) {
        var params = new java.util.HashMap<>(wanted);
        if (!credit) {
            params.remove("credit");
        }
        writer.execute(() -> {
            if (watch.stopped()) {
                return;
            }
            int stream = nextStream.getAndAdd(2);
            if (credit) {
                watch.grantWith(n -> writer.execute(() -> grant(stream, n)));
            }
            try {
                sendFrame(
                        stream,
                        0x06,
                        "",
                        params,
                        new byte[0],
                        frame -> {
                            if (frame.op == CHANGE) {
                                watch.offer(frame);
                            } else if (frame.op == STARTED) {
                                return; // the acknowledgement of the start: not a record
                            } else if (endStream(stream)) {
                                watch.finish(frame);
                            }
                        },
                        deadline());
                watch.closeWith(() -> writer.execute(() -> {
                    if (endStream(stream)) {
                        cancel(stream);
                    }
                }));
            } catch (RuntimeException e) {
                watch.fail(e);
            }
        });
    }

    /** No reader callback waits for demand or calls application code. */
    private static final class WatchSubscription<T> implements java.util.concurrent.Flow.Subscription {
        private final java.util.concurrent.Flow.Subscriber<? super T> subscriber;
        private final Function<Change, T> decode;
        private final int capacity;
        private final java.util.ArrayDeque<Received> buffer = new java.util.ArrayDeque<>();
        private long demand;
        private boolean active;
        private boolean draining;
        private boolean cancelled;
        private Received terminal;
        private Throwable error;
        private Runnable close;
        /** Gives the server credit for records delivered; null without credit. */
        private java.util.function.IntConsumer grant;

        private int delivered;

        synchronized void grantWith(java.util.function.IntConsumer grant) {
            this.grant = grant;
        }

        private synchronized void delivered() {
            if (grant != null && !stopped() && ++delivered >= Math.max(1, capacity / 2)) {
                grant.accept(delivered);
                delivered = 0;
            }
        }

        WatchSubscription(
                java.util.concurrent.Flow.Subscriber<? super T> subscriber, Function<Change, T> decode, int capacity) {
            this.subscriber = subscriber;
            this.decode = decode;
            this.capacity = capacity;
        }

        synchronized boolean activate() {
            active = true;
            schedule();
            return !stopped();
        }

        synchronized boolean stopped() {
            return cancelled || terminal != null || error != null;
        }

        synchronized void closeWith(Runnable close) {
            if (stopped()) {
                close.run();
            } else {
                this.close = close;
            }
        }

        private void closeStream() {
            if (close != null) {
                close.run();
                close = null;
            }
        }

        @Override
        public synchronized void request(long n) {
            if (cancelled || error != null) {
                return;
            }
            if (n <= 0) {
                fail(new IllegalArgumentException("Flow demand must be positive"));
                return;
            }
            demand = n > Long.MAX_VALUE - demand ? Long.MAX_VALUE : demand + n;
            schedule();
        }

        @Override
        public synchronized void cancel() {
            cancelled = true;
            buffer.clear();
            closeStream();
        }

        synchronized void offer(Received frame) {
            if (stopped()) {
                return;
            }
            if (buffer.size() == capacity) {
                fail(OliviaDbException.unavailable(
                        "change buffer full (" + capacity + " frames): resume from the last delivered position", null));
                return;
            }
            buffer.addLast(frame);
            schedule();
        }

        synchronized void fail(Throwable why) {
            if (!cancelled && error == null) {
                error = why;
                buffer.clear();
                closeStream();
                schedule();
            }
        }

        synchronized void finish(Received frame) {
            if (!stopped()) {
                terminal = frame;
                if (frame.op != END) {
                    buffer.clear();
                }
                closeStream();
                schedule();
            }
        }

        private void schedule() {
            if (active
                    && !draining
                    && !cancelled
                    && (error != null || terminal != null && buffer.isEmpty() || demand > 0 && !buffer.isEmpty())) {
                draining = true;
                CompletableFuture.runAsync(this::drain);
            }
        }

        private void drain() {
            while (true) {
                Received change;
                Received end = null;
                Throwable failure = null;
                synchronized (this) {
                    if (cancelled) {
                        return;
                    }
                    if (error != null || terminal != null && buffer.isEmpty()) {
                        cancelled = true;
                        end = terminal;
                        failure = error;
                        change = null;
                    } else if (demand > 0 && !buffer.isEmpty()) {
                        if (demand != Long.MAX_VALUE) {
                            demand--;
                        }
                        change = buffer.removeFirst();
                    } else {
                        draining = false;
                        return;
                    }
                }
                if (change == null) {
                    if (failure == null && end.op != END) {
                        failure = streamFailure(end);
                    }
                    if (failure != null) {
                        subscriber.onError(failure);
                    } else {
                        subscriber.onComplete();
                    }
                    return;
                }
                T value;
                try {
                    value = java.util.Objects.requireNonNull(decode.apply(new Change(change.body, change.descs)));
                } catch (Throwable decodeFailure) {
                    fail(decodeFailure);
                    continue;
                }
                try {
                    subscriber.onNext(value);
                } catch (Throwable subscriberFailure) {
                    cancel();
                    return;
                }
                delivered();
            }
        }

        private static Throwable streamFailure(Received end) {
            try {
                if (end.closed != null) {
                    return end.op == -2
                            ? neverSent(end.closed)
                            : lost("the connection ended: " + end.closed, false, null);
                }
                return end.op == ERROR
                        ? problem(end.body, 0)
                        : new NativeProtocolException(String.format("opcode 0x%02x in a change stream", end.op));
            } catch (RuntimeException badFrame) {
                return badFrame;
            }
        }
    }

    /**
     * A change stream ({@code CHANGES}): its records as they come. Read by one thread at a time; it
     * shares the connection with other requests, and {@link #close} cancels it.
     */
    public static final class Changes implements Iterator<Change>, Iterable<Change>, AutoCloseable {
        private final NativeClient conn;
        private final int stream;
        private final BlockingQueue<Received> q;
        private Change pending;
        private boolean ended;
        private final String start;
        /** The credit the stream was opened with (0: the server does none). */
        private final int window;

        private int taken;

        Changes(NativeClient conn, int stream, BlockingQueue<Received> q, String start, int window) {
            this.conn = conn;
            this.stream = stream;
            this.q = q;
            this.start = start;
            this.window = window;
        }

        /** The position the stream starts after, as the server fixed it; empty when it did not say. */
        public java.util.Optional<String> startPosition() {
            return java.util.Optional.ofNullable(start);
        }

        /** Whether the server acknowledged the start ({@link #startPosition()} is present). */
        public boolean startConfirmed() {
            return start != null;
        }

        @Override
        public boolean hasNext() {
            if (pending != null) {
                return true;
            }
            if (ended) {
                return false;
            }
            Received r = take(q);
            while (r.closed == null && r.op == STARTED) {
                r = take(q);
            }
            if (r.closed != null) {
                ended = true;
                // A lost connection is no end of the stream (OliviaDB/oliviadb#1167).
                throw OliviaDbException.unavailable(r.closed, new IOException(r.closed));
            } else if (r.op == CHANGE) {
                pending = new Change(r.body, r.descs);
                if (window > 0 && ++taken >= Math.max(1, window / 2)) {
                    conn.grant(stream, taken);
                    taken = 0;
                }
                return true;
            } else if (r.op == END) {
                ended = true;
                return false;
            } else if (r.op == ERROR) {
                ended = true;
                throw problem(r.body, 0);
            }
            ended = true;
            throw new NativeProtocolException(String.format("opcode 0x%02x in a change stream", r.op));
        }

        /** The open stream is its own iterator; it cannot be traversed a second time. */
        @Override
        public Iterator<Change> iterator() {
            return this;
        }

        /** A sequential view of the remaining changes. Closing the view cancels the watch. */
        public java.util.stream.Stream<Change> asStream() {
            return java.util.stream.StreamSupport.stream(spliterator(), false).onClose(this::close);
        }

        @Override
        public Change next() {
            if (!hasNext()) {
                throw new NoSuchElementException();
            }
            Change c = pending;
            pending = null;
            return c;
        }

        @Override
        public void close() {
            if (conn.endStream(stream)) {
                conn.cancel(stream);
            }
            // Wakes a thread that waits for the next record: the stream then has ended.
            q.add(new Received(END, 0, new byte[0], Map.of(), null));
        }
    }

    /** One change record. */
    public static final class Change {
        private final byte[] body;
        private final Map<Long, Desc> descs;

        Change(byte[] body, Map<Long, Desc> descs) {
            this.body = body;
            this.descs = descs;
        }

        /** The record as the HTTP change stream's JSON object. */
        public ObjectNode toJson() {
            Rd r = new Rd(body);
            int cflags = r.u8();
            String position = r.str();
            long version = r.u64();
            String op;
            switch (r.u8()) {
                case 1:
                    op = "insert";
                    break;
                case 2:
                    op = "replace";
                    break;
                case 3:
                    op = "delete";
                    break;
                default:
                    throw new NativeProtocolException("change op");
            }
            int at = r.take(16);
            String id = hex(body, at, 16);
            String parent = r.str();
            ObjectNode last = null;
            Desc lastDesc = null;
            ObjectNode rec = F.objectNode();
            List<Object[]> sides = new ArrayList<>();
            for (int bit : new int[] {1, 2}) {
                if ((cflags & bit) != 0) {
                    Entry e = entry(r, descs);
                    if (e.node == null) {
                        throw new NativeProtocolException("an entry in a change");
                    }
                    last = e.node.toJson(parent, false);
                    lastDesc = e.node.desc;
                    sides.add(new Object[] {bit, last});
                }
            }
            if (sides.isEmpty() && r.p == r.end) {
                // The frame an erasure had before the server sent its identity (0.5.2 and older): it ends
                // at the parent, no node and no path. It is an erasure whose identity is unknown
                // (OliviaDB/oliviadb#308: a mixed deployment must not fail at it).
                ObjectNode erased = F.objectNode();
                erased.put("key", id);
                erased.put("position", position);
                erased.put("collection", "");
                erased.put("path", "");
                erased.put("type", "");
                erased.putNull("node_key");
                erased.put("op", op);
                erased.set("version", intJson(new BigInteger(Long.toUnsignedString(version))));
                erased.putNull("layout");
                erased.put("erased", true);
                return erased;
            }
            if ((cflags & 4) != 0) {
                // The data subject was erased: no node, so its identity follows the parent (spec
                // native-protocol.md 6.2: path, type, key as JSON text). The record is the HTTP stream's
                // with "erased": true and neither "before" nor "after".
                String path = r.str();
                String type = r.str();
                JsonNode nodeKey;
                try {
                    nodeKey = OliviaDbClient.JSON.readTree(r.str());
                } catch (IOException e) {
                    throw new NativeProtocolException("an erased change's key: " + e.getMessage());
                }
                ObjectNode erased = F.objectNode();
                erased.put("key", id);
                erased.put("position", position);
                erased.put("collection", path.contains("/") ? path.substring(0, path.indexOf('/')) : path);
                erased.put("path", path);
                erased.put("type", type);
                erased.set("node_key", nodeKey);
                erased.put("op", op);
                erased.set("version", intJson(new BigInteger(Long.toUnsignedString(version))));
                erased.putNull("layout");
                erased.put("erased", true);
                return erased;
            }
            if (last == null) {
                throw new NativeProtocolException("a change without a node");
            }
            rec.put("key", id);
            rec.put("position", position);
            rec.put("collection", lastDesc.aggregate());
            rec.set("path", last.get("path"));
            rec.put("type", lastDesc.typeName());
            rec.set("node_key", last.get("key"));
            rec.put("op", op);
            rec.set("version", intJson(new BigInteger(Long.toUnsignedString(version))));
            rec.set("layout", last.get("layout"));
            for (Object[] s : sides) {
                rec.set((Integer) s[0] == 1 ? "before" : "after", ((ObjectNode) s[1]).get("fields"));
            }
            return rec;
        }
    }

    static OliviaDbException problem(byte[] body, int skip) {
        Rd r = new Rd(body);
        r.p = skip;
        int st = r.u16();
        int at = r.lp();
        JsonNode p;
        try {
            p = OliviaDbClient.JSON.readTree(body, at, r.p - at);
        } catch (IOException e) {
            throw new NativeProtocolException(e.getMessage());
        }
        int status = p.path("status").asInt(0);
        return OliviaDbException.of(status == 0 ? st : status, p);
    }

    /**
     * Closes the connection: requests in flight fail as a lost connection does ({@link
     * OliviaDbException.OutcomeUnknownException} for a write), later ones with {@link
     * OliviaDbException.UnavailableException} ("closed by the client").
     */
    @Override
    public void close() {
        closed.compareAndSet(null, "closed by the client");
        cleanable.clean();
    }

    /**
     * One fuzz input for the decoders of what a server sends (the Jazzer test {@code DecoderFuzzTest}
     * drives it): a sequence of {@code [kind][length: u16 big-endian][body]}. An even kind is a DESCRIBE
     * body (its layout is kept, as a connection keeps it); an odd kind is a ROWS body, decoded with the
     * layouts described so far: every entry, every node's fields, key parts and JSON. A malformed body
     * throws {@link NativeProtocolException}, which this swallows; any other exception is a decoder bug
     * and propagates. Returns how many nodes decoded.
     */
    static int fuzzFrames(byte[] data) {
        Map<Long, Desc> descs = new HashMap<>();
        int at = 0;
        int nodes = 0;
        while (data.length - at >= 3) {
            int kind = data[at] & 0xFF;
            int n = Math.min(((data[at + 1] & 0xFF) << 8) | (data[at + 2] & 0xFF), data.length - at - 3);
            byte[] body = Arrays.copyOfRange(data, at + 3, at + 3 + n);
            at += 3 + n;
            if (kind % 2 == 0) {
                try {
                    Map.Entry<Long, Desc> d = describe(body);
                    if (descs.size() < 64) {
                        descs.put(d.getKey(), d.getValue());
                    }
                } catch (NativeProtocolException e) {
                    // a malformed DESCRIBE: refused, as the connection would close
                }
                continue;
            }
            Rows rows = new Rows();
            rows.frames.add(body);
            rows.frameDescs.add(new HashMap<>(descs));
            try {
                for (Entry e : rows.entries()) {
                    if (e.node == null) {
                        continue;
                    }
                    nodes++;
                    Node node = e.node;
                    node.toJson("", true);
                    node.keyParts();
                    node.segment();
                    node.ordinal();
                    for (Field f : node.desc.fields) {
                        node.str(f);
                        node.integer(f);
                        node.decimal(f);
                        node.timestamp(f);
                        node.date(f);
                        node.json(f);
                    }
                }
            } catch (NativeProtocolException e) {
                // a malformed ROWS body: refused
            }
            for (boolean listing : new boolean[] {false, true}) {
                try {
                    rows.toJson(listing);
                } catch (NativeProtocolException | ListingAnswer e) {
                    // refused
                }
            }
        }
        return nodes;
    }
}
