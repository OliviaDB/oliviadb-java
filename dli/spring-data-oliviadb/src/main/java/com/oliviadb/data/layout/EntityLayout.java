// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.layout;

import com.oliviadb.data.mapping.OliviaDbPersistentEntity;
import com.oliviadb.data.mapping.OliviaDbPersistentProperty;
import com.oliviadb.dli.Runtime;
import com.oliviadb.dli.mapping.Codecs;
import com.oliviadb.dli.mapping.Field;
import com.oliviadb.dli.mapping.FieldType;
import com.oliviadb.dli.mapping.When;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.data.mapping.MappingException;

/** The {@link SegmentLayout} of a mapped segment type in a runtime (character set, byte order). */
public final class EntityLayout implements SegmentLayout {
    private final String database;
    private final String nodeType;
    private final int length;
    private final List<LayoutField> fields;
    private final List<LayoutVariant> variants;
    private final String sourceName;
    private final String sourceText;
    private final Charset charset;
    private final Runtime rt;
    // The numbers of the fields with @Field(signLeading), @Field(signSeparate) and @Field(nativeOrder).
    private final Set<Integer> signLeading;
    private final Set<Integer> signSeparate;
    private final Set<Integer> nativeOrder;

    private EntityLayout(
            String database,
            String nodeType,
            int length,
            List<LayoutField> fields,
            List<LayoutVariant> variants,
            String sourceName,
            String sourceText,
            Runtime rt,
            Set<Integer> signLeading,
            Set<Integer> signSeparate,
            Set<Integer> nativeOrder) {
        this.signLeading = Set.copyOf(signLeading);
        this.signSeparate = Set.copyOf(signSeparate);
        this.nativeOrder = Set.copyOf(nativeOrder);
        this.database = database;
        this.nodeType = nodeType;
        this.length = length;
        this.fields = List.copyOf(fields);
        this.variants = List.copyOf(variants);
        this.sourceName = sourceName;
        this.sourceText = sourceText;
        this.charset = rt.charset;
        this.rt = rt;
    }

    /** The CCSID of a runtime's character set (37 for EBCDIC code page 037, 819 for ISO-8859-1). */
    static String ccsid(Runtime rt) {
        return switch (rt.charset.name()) {
            case "IBM037" -> "37";
            case "ISO-8859-1" -> "819";
            default -> rt.charset.name();
        };
    }

    private static String encoding(Field f, Runtime rt) {
        // The layout encodings (spec schema.md 4.1) have none for a leading sign: the server is told bytes, which
        // it shows as they are, never as another number. COMP-5 in an ASCII runtime is little-endian binary.
        // A separate sign has none either: the server is told the characters.
        if (f.type() == FieldType.ZONED && f.signSeparate()) {
            return "char(" + ccsid(rt) + ")";
        }
        if (f.type() == FieldType.ZONED && f.signLeading()) {
            return "bytes";
        }
        if (f.type() == FieldType.BINARY && f.nativeOrder() && rt != Runtime.EBCDIC) {
            return "binary-le";
        }
        return switch (f.type()) {
            case CHAR -> "char(" + ccsid(rt) + ")";
            case ZONED -> "zoned";
            case PACKED -> "packed";
            case BINARY -> rt.bigEndian ? "binary-be" : "binary-le";
            case HEX -> "bytes";
        };
    }

    /** The layout a segment type's {@code @Field}s define (checked: inside the segment, variants name a field). */
    public static EntityLayout of(OliviaDbPersistentEntity<?> e, Runtime rt) {
        String type = e.getType().getName();
        record F(OliviaDbPersistentProperty p, Field f) {}
        List<F> fs = new ArrayList<>();
        int end = 0;
        for (OliviaDbPersistentProperty p : e.fields()) {
            Field f = p.field();
            if (f.length() <= 0 || f.offset() < 0) {
                throw new MappingException(type + "." + p.getName() + ": bad offset or length");
            }
            fs.add(new F(p, f));
            end = Math.max(end, f.offset() + f.length());
        }
        fs.sort(Comparator.<F>comparingInt(x -> x.f.offset()).thenComparing(x -> x.p.fieldName()));
        List<String> lines = new ArrayList<>();
        for (F x : fs) {
            lines.add(fieldLine(x.p, x.f));
        }
        Map<String, Integer> numbers = new LinkedHashMap<>();
        List<LayoutField> common = new ArrayList<>();
        Map<String, List<LayoutField>> byVariant = new LinkedHashMap<>();
        Map<String, Object[]> variantKey = new LinkedHashMap<>();
        for (int i = 0; i < fs.size(); i++) {
            numbers.putIfAbsent(fs.get(i).p.fieldName(), i + 1);
        }
        Set<Integer> leading = new HashSet<>();
        Set<Integer> separate = new HashSet<>();
        Set<Integer> natives = new HashSet<>();
        for (int i = 0; i < fs.size(); i++) {
            F x = fs.get(i);
            if (x.f.signLeading()) {
                leading.add(i + 1);
            }
            if (x.f.signSeparate()) {
                separate.add(i + 1);
            }
            if (x.f.nativeOrder()) {
                natives.add(i + 1);
            }
            LayoutField lf = new LayoutField(
                    i + 1,
                    x.p.fieldName(),
                    x.f.offset(),
                    x.f.length(),
                    x.f.type(),
                    encoding(x.f, rt),
                    x.f.scale(),
                    x.f.signed());
            When w = x.p.when();
            if (w == null) {
                common.add(lf);
                continue;
            }
            Integer d = numbers.get(w.field());
            if (d == null) {
                throw new MappingException(type + ": the variant of " + x.p.getName() + " names no field " + w.field());
            }
            String[] vals = w.values().clone();
            Arrays.sort(vals);
            String k = d + "=" + String.join("\u0000", vals);
            byVariant.computeIfAbsent(k, z -> new ArrayList<>()).add(lf);
            variantKey.putIfAbsent(k, new Object[] {d, List.of(vals)});
        }
        List<LayoutVariant> vs = new ArrayList<>();
        for (var en : byVariant.entrySet()) {
            Object[] k = variantKey.get(en.getKey());
            @SuppressWarnings("unchecked")
            List<String> values = (List<String>) k[1];
            vs.add(new LayoutVariant((Integer) k[0], values, en.getValue()));
        }
        vs.sort(Comparator.comparingInt(LayoutVariant::discriminator)
                .thenComparing(v -> String.join("\u0000", v.values())));
        int len = e.findAnnotation(com.oliviadb.dli.mapping.Segment.class).length();
        if (len <= 0) {
            len = end;
        }
        if (end > len) {
            throw new MappingException(type + ": fields end at " + end + ", the segment has " + len + " bytes");
        }
        return new EntityLayout(
                e.database(),
                e.segmentName(),
                len,
                common,
                vs,
                type,
                mappingText(e, type, len, lines),
                rt,
                leading,
                separate,
                natives);
    }

    /**
     * The source text of a Java layout (spec {@code schema.md} 4.2, "Source texts"): the class's
     * mapping as its annotations declare it, the {@code @Segment} of the class, its name, then
     * one line per field in the layout's order (offset, then name), with its {@code @When}.
     */
    private static String mappingText(OliviaDbPersistentEntity<?> e, String type, int len, List<String> lines) {
        StringBuilder b = new StringBuilder("@Segment(name = ")
                .append(str(e.segmentName()))
                .append(", database = ")
                .append(str(e.database()))
                .append(", length = ")
                .append(len)
                .append(")\n")
                .append(type)
                .append('\n');
        for (String l : lines) {
            b.append(l).append('\n');
        }
        return b.toString();
    }

    private static String fieldLine(OliviaDbPersistentProperty p, Field f) {
        StringBuilder b = new StringBuilder();
        When w = p.when();
        if (w != null) {
            b.append("@When(field = ").append(str(w.field())).append(", values = {");
            for (int i = 0; i < w.values().length; i++) {
                b.append(i > 0 ? ", " : "").append(str(w.values()[i]));
            }
            b.append("}) ");
        }
        b.append("@Field(name = ")
                .append(str(p.fieldName()))
                .append(", offset = ")
                .append(f.offset())
                .append(", length = ")
                .append(f.length())
                .append(", type = ")
                .append(f.type());
        if (f.type() == FieldType.ZONED || f.type() == FieldType.PACKED || f.type() == FieldType.BINARY) {
            b.append(", scale = ").append(f.scale()).append(", signed = ").append(f.signed());
        }
        if (f.signLeading()) {
            b.append(", signLeading = true");
        }
        if (f.signSeparate()) {
            b.append(", signSeparate = true");
        }
        if (f.nativeOrder()) {
            b.append(", nativeOrder = true");
        }
        return b.append(") ").append(p.getName()).toString();
    }

    /** The class's mapping as text: the {@code text} of the layout's source. */
    public String sourceText() {
        return sourceText;
    }

    @Override
    public String nodeType() {
        return nodeType;
    }

    @Override
    public String database() {
        return database;
    }

    @Override
    public int length() {
        return length;
    }

    @Override
    public List<LayoutField> fields() {
        return fields;
    }

    @Override
    public List<LayoutVariant> variants() {
        return variants;
    }

    @Override
    public String sourceKind() {
        return "java";
    }

    @Override
    public String sourceName() {
        return sourceName;
    }

    private LayoutField field(int number) {
        for (LayoutField f : fields) {
            if (f.number() == number) {
                return f;
            }
        }
        for (LayoutVariant v : variants) {
            for (LayoutField f : v.fields()) {
                if (f.number() == number) {
                    return f;
                }
            }
        }
        throw new IllegalStateException("no field " + number);
    }

    @Override
    public int variantOf(byte[] b) {
        for (int i = 0; i < variants.size(); i++) {
            LayoutVariant v = variants.get(i);
            LayoutField d = field(v.discriminator());
            if (d.offset() + d.length() > b.length) {
                continue;
            }
            String val = switch (d.type()) {
                case CHAR -> Codecs.decodeChar(b, d.offset(), d.length(), charset);
                case PACKED ->
                    Codecs.decodePacked(b, d.offset(), d.length(), d.scale()).toPlainString();
                case ZONED ->
                    Codecs.decodeZoned(
                                    b,
                                    d.offset(),
                                    d.length(),
                                    d.scale(),
                                    rt,
                                    signLeading.contains(d.number()),
                                    signSeparate.contains(d.number()))
                            .toPlainString();
                case BINARY ->
                    Codecs.decodeBinary(
                                    b,
                                    d.offset(),
                                    d.length(),
                                    d.scale(),
                                    d.signed(),
                                    rt,
                                    nativeOrder.contains(d.number()))
                            .toPlainString();
                case HEX -> java.util.HexFormat.of().formatHex(b, d.offset(), d.offset() + d.length());
            };
            if (v.values().contains(val)) {
                return i + 1;
            }
        }
        return 0;
    }

    @Override
    public String canonicalJson() {
        return json(false);
    }

    @Override
    public String registrationJson() {
        return json(true);
    }

    private String json(boolean source) {
        StringBuilder b = new StringBuilder("{\"fields\":");
        fields(b, fields);
        b.append(",\"ims\":{\"dbd\":").append(str(database)).append('}');
        b.append(",\"length\":").append(length);
        b.append(",\"node_type\":").append(str(nodeType));
        if (source) {
            b.append(",\"source\":{\"kind\":\"java\",\"name\":")
                    .append(str(sourceName))
                    .append(",\"text\":")
                    .append(str(sourceText))
                    .append('}');
        }
        b.append(",\"variants\":[");
        for (int i = 0; i < variants.size(); i++) {
            LayoutVariant v = variants.get(i);
            if (i > 0) {
                b.append(',');
            }
            b.append("{\"discriminator\":").append(v.discriminator()).append(",\"fields\":");
            fields(b, v.fields());
            b.append(",\"values\":[");
            for (int j = 0; j < v.values().size(); j++) {
                b.append(j > 0 ? "," : "").append(str(v.values().get(j)));
            }
            b.append("]}");
        }
        return b.append("]}").toString();
    }

    private static void fields(StringBuilder b, List<LayoutField> fs) {
        b.append('[');
        for (int i = 0; i < fs.size(); i++) {
            LayoutField f = fs.get(i);
            if (i > 0) {
                b.append(',');
            }
            b.append("{\"encoding\":").append(str(f.encoding()));
            b.append(",\"length\":").append(f.length());
            b.append(",\"name\":").append(str(f.name()));
            b.append(",\"number\":").append(f.number());
            b.append(",\"offset\":").append(f.offset());
            if (f.numeric() && !f.encoding().equals("bytes") && !f.encoding().startsWith("char(")) {
                b.append(",\"scale\":").append(f.scale()).append(",\"signed\":").append(f.signed());
            }
            b.append('}');
        }
        b.append(']');
    }

    private static String str(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            if (c == '"' || c == '\\') {
                b.append('\\').append(c);
            } else if (c < 0x20) {
                b.append(String.format("\\u%04x", (int) c));
            } else {
                b.append(c);
            }
        }
        return b.append('"').toString();
    }

    @Override
    public String toString() {
        return registrationJson();
    }
}
