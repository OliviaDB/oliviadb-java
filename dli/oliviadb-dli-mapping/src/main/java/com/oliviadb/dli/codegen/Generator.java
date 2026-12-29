// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli.codegen;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Java records for the segments of a semantic catalog ({@code oliviadb-catalog} output): one
 * {@code @Segment} record per segment of each DBD, its components from the copybook
 * layout the catalog bound to the segment (names, offsets, encodings with scale and sign,
 * REDEFINES variants as {@code @When}, 88-level values as constants), or from the DBD's
 * FIELD statements for a segment no program binds. The key component carries the DBD's
 * sequence field name.
 *
 * <pre>java -cp ... com.oliviadb.dli.codegen.Generator catalog.json com.example.db out/dir</pre>
 */
public final class Generator {
    private final String pkg;
    private final Map<String, String> files = new LinkedHashMap<>();

    /** Creates a record generator targeting the given Java root package {@code pkg}. */
    public Generator(String pkg) {
        this.pkg = pkg;
    }

    /** CLI entry point: expects {@code CATALOG.json PACKAGE OUTDIR} and writes generated Java record sources. */
    public static void main(String[] a) throws IOException {
        if (a.length != 3) {
            System.err.println("usage: Generator CATALOG.json PACKAGE OUTDIR");
            System.exit(2);
        }
        Generator g = new Generator(a[1]);
        g.generate(new ObjectMapper().readTree(Files.readString(Path.of(a[0]))));
        for (Path p : g.write(Path.of(a[2]))) {
            System.out.println(p);
        }
    }

    /** Source files (path relative to the source root to text). */
    public Map<String, String> files() {
        return files;
    }

    /** Writes all generated Java source files under {@code root} and returns their paths. */
    public List<Path> write(Path root) throws IOException {
        List<Path> out = new ArrayList<>();
        for (var e : files.entrySet()) {
            Path p = root.resolve(e.getKey());
            Files.createDirectories(p.getParent());
            Files.writeString(p, e.getValue());
            out.add(p);
        }
        return out;
    }

    static String camel(String cobol, boolean upper) {
        StringBuilder s = new StringBuilder();
        boolean up = upper;
        for (char c : cobol.toLowerCase(Locale.ROOT).toCharArray()) {
            if (c == '-' || c == '_' || c == ' ' || c == '#' || c == '@' || c == '$') {
                up = true;
            } else if (Character.isLetterOrDigit(c)) {
                s.append(up ? Character.toUpperCase(c) : c);
                up = false;
            }
        }
        if (s.length() == 0 || Character.isDigit(s.charAt(0))) {
            s.insert(0, upper ? "S" : "f");
        }
        return s.toString();
    }

    static String constant(String cobol) {
        String s = cobol.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]+", "_");
        return Character.isDigit(s.charAt(0)) ? "V_" + s : s;
    }

    static String lit(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    /** One generated component. */
    private record Comp(
            String name,
            String field,
            int offset,
            int len,
            String type,
            int scale,
            boolean signed,
            JsonNode when,
            JsonNode labels,
            String description) {}

    /** Generates Java record sources in memory from the parsed semantic {@code catalog} JSON tree. */
    public void generate(JsonNode catalog) {
        Map<String, JsonNode> bound = new HashMap<>();
        for (JsonNode s : catalog.path("segments")) {
            bound.put(s.path("dbd").asText() + "/" + s.path("segment").asText(), s);
        }
        for (JsonNode db : catalog.path("databases")) {
            String dbd = db.path("dbd").asText();
            String sub = dbd.toLowerCase(Locale.ROOT);
            Map<String, String> classOf = new HashMap<>();
            for (JsonNode seg : db.path("segments")) {
                classOf.put(seg.path("name").asText(), camel(seg.path("name").asText(), true));
            }
            for (JsonNode seg : db.path("segments")) {
                String name = seg.path("name").asText();
                JsonNode b = bound.get(dbd + "/" + name);
                List<Comp> comps = new ArrayList<>();
                if (b != null) {
                    for (JsonNode f : b.path("fields")) {
                        JsonNode e = f.path("encoding");
                        comps.add(new Comp(
                                camel(f.path("name").asText(), false),
                                f.path("name").asText(),
                                f.path("offset").asInt(),
                                f.path("len").asInt(),
                                e.path("type").asText("char"),
                                e.path("scale").asInt(0),
                                e.path("signed").asBoolean(true),
                                f.path("when").isObject() ? f.path("when") : null,
                                f.path("labels"),
                                f.path("description").isTextual()
                                        ? f.path("description").asText()
                                        : null));
                    }
                } else {
                    for (JsonNode f : seg.path("fields")) {
                        String t = switch (f.path("type").asText("C")) {
                            case "P" -> "packed";
                            case "Z" -> "zoned";
                            case "F", "H" -> "binary";
                            case "X" -> "hex";
                            default -> "char";
                        };
                        comps.add(new Comp(
                                camel(f.path("name").asText(), false),
                                f.path("name").asText(),
                                f.path("offset").asInt(),
                                f.path("len").asInt(),
                                t,
                                0,
                                true,
                                null,
                                null,
                                null));
                    }
                }
                String key = seg.path("key").isTextual() ? seg.path("key").asText() : null;
                JsonNode keyField = null;
                for (JsonNode f : seg.path("fields")) {
                    if (f.path("name").asText().equals(key)) {
                        keyField = f;
                    }
                }
                String parent = seg.path("parent").isTextual()
                        ? classOf.get(seg.path("parent").asText())
                        : null;
                String cls = classOf.get(name);
                files.put(
                        pkg.replace('.', '/') + "/" + sub + "/" + cls + ".java",
                        record(
                                pkg + "." + sub,
                                cls,
                                dbd,
                                name,
                                seg.path("bytes").asInt(),
                                parent,
                                comps,
                                key,
                                keyField,
                                b != null ? b.path("source").asText(null) : null));
            }
        }
    }

    private static String javaType(Comp c) {
        boolean variant = c.when != null;
        return switch (c.type) {
            case "char" -> "String";
            case "hex" -> "byte[]";
            default -> {
                int digits = switch (c.type) {
                    case "packed" -> 2 * c.len - 1;
                    case "zoned" -> c.len;
                    default -> c.len >= 8 ? 19 : c.len * 2 + 1;
                };
                if (c.scale > 0 || digits > 18 || ("binary".equals(c.type) && !c.signed && c.len >= 8)) {
                    yield "BigDecimal";
                }
                yield variant ? "Long" : "long";
            }
        };
    }

    private String record(
            String p,
            String cls,
            String dbd,
            String seg,
            int bytes,
            String parent,
            List<Comp> comps,
            String key,
            JsonNode keyField,
            String source) {
        StringBuilder s = new StringBuilder();
        s.append("// Generated by com.oliviadb.dli.codegen.Generator from a semantic catalog; do not edit.\n");
        s.append("package ").append(p).append(";\n\n");
        s.append("import com.oliviadb.dli.mapping.*;\n");
        if (comps.stream().anyMatch(c -> "BigDecimal".equals(javaType(c)))) {
            s.append("import java.math.BigDecimal;\n");
        }
        s.append("\n/** Segment ").append(seg).append(" of ").append(dbd);
        if (source != null) {
            s.append(" (layout: ").append(source.replace("*/", "* /")).append(")");
        }
        s.append(". */\n");
        s.append("@Segment(name = ")
                .append(lit(seg))
                .append(", database = ")
                .append(lit(dbd))
                .append(", length = ")
                .append(bytes);
        if (parent != null) {
            s.append(", parent = ").append(parent).append(".class");
        }
        s.append(")\npublic record ").append(cls).append("(\n");
        Set<String> used = new HashSet<>();
        List<String> params = new ArrayList<>();
        List<String> consts = new ArrayList<>();
        boolean keyDone = false;
        for (Comp c : comps) {
            String n = c.name;
            for (int i = 2; !used.add(n); i++) {
                n = c.name + i;
            }
            StringBuilder a = new StringBuilder("        ");
            if (c.description != null) {
                a.append("/** ").append(c.description.replace("*/", "* /")).append(" */ ");
            }
            boolean isKey = !keyDone
                    && keyField != null
                    && keyField.path("offset").asInt() == c.offset
                    && keyField.path("len").asInt() == c.len;
            if (isKey) {
                keyDone = true;
                a.append(c.field.equals(key) ? "@Key " : "@Key(" + lit(key) + ") ");
            }
            if (c.when != null) {
                a.append("@When(field = ")
                        .append(lit(c.when.path("field").asText()))
                        .append(", values = {");
                List<String> vs = new ArrayList<>();
                for (JsonNode v : c.when.path("values")) {
                    vs.add(lit(v.asText()));
                }
                a.append(String.join(", ", vs)).append("}) ");
            }
            a.append("@Field(name = ")
                    .append(lit(c.field))
                    .append(", offset = ")
                    .append(c.offset)
                    .append(", length = ")
                    .append(c.len);
            if (!"char".equals(c.type)) {
                a.append(", type = FieldType.").append(c.type.toUpperCase(Locale.ROOT));
            }
            if (c.scale != 0) {
                a.append(", scale = ").append(c.scale);
            }
            if (!"char".equals(c.type) && !"hex".equals(c.type) && !c.signed) {
                a.append(", signed = false");
            }
            a.append(") ").append(javaType(c)).append(" ").append(n);
            params.add(a.toString());
            if (c.labels != null) {
                for (JsonNode l : c.labels) {
                    String v = l.get(0).asText();
                    String label = l.get(1).asText();
                    String jt = javaType(c);
                    String val = "String".equals(jt)
                            ? lit(v)
                            : "BigDecimal".equals(jt)
                                    ? "new BigDecimal(" + lit(v) + ")"
                                    : v + ("long".equalsIgnoreCase(jt) ? "L" : "");
                    consts.add("    /** " + c.field + " value of condition " + label + ". */\n    public static final "
                            + ("Long".equals(jt) ? "long" : jt) + " " + constant(label) + " = " + val + ";\n");
                }
            }
        }
        s.append(String.join(",\n", params)).append(") {\n");
        for (String c : consts) {
            s.append(c);
        }
        s.append("}\n");
        return s.toString();
    }
}
