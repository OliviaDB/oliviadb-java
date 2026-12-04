// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * A node type as generated code describes it: what the runtime decodes a node into its model by,
 * and writes patches and new nodes by.
 *
 * @param <M> the model
 * @param tpath the type path ({@code Customer/Account})
 * @param layout the layout id ({@code sha256:...}) in the schema the code was generated from
 * @param numbered the model's fields as (number, name, type text): how a node written with
 *     another layout of the type is read ({@link #adapt})
 * @param key the key parts
 * @param twin whether nodes are twins (an ordinal in their paths)
 * @param fields the fields a read shows (masked ones as strings)
 * @param children the child listings a tree read fills: the model's component, the child type's
 *     name and its table
 * @param decl every field of the type as declared: what patches and new nodes are written with
 * @param writable the model's components a write may send back (not masked)
 * @param make the model from the values by the language's names
 */
public record ModelType<M>(
        String tpath,
        String layout,
        List<Numbered> numbered,
        Map<String, F> key,
        boolean twin,
        Map<String, F> fields,
        Map<String, Child> children,
        Map<String, F> decl,
        List<String> writable,
        Function<Map<String, Object>, M> make) {

    /**
     * A child listing.
     *
     * @param type the child type's name
     * @param model its table
     */
    public record Child(String type, Supplier<ModelType<?>> model) {}

    /**
     * A field by number: its name and its type as type descriptors write it ({@code string(80)},
     * {@code decimal(18,2)}, the canonical JSON of an enum or a reference).
     *
     * @param number the field's number
     * @param name its name
     * @param type its type
     */
    public record Numbered(int number, String name, String type) {}

    /**
     * The value a field has in a version written before the field existed ({@code spec/schema.md}
     * 4.5), by its type as descriptors write it, in the network API's JSON form: an empty string,
     * zero, false, the first member of an enum, 1970-01-01 for a date and 1970-01-01T00:00:00Z for
     * a timestamp, bytes of zeros, an empty reference.
     */
    public static JsonNode defaultOf(String ty) {
        JsonNodeFactory j = JsonNodeFactory.instance;
        if (ty.startsWith("string(") || "text".equals(ty)) {
            return j.textNode("");
        }
        if (ty.startsWith("bytes(") && ty.endsWith(")")) {
            return j.textNode("00"
                    .repeat(Integer.parseInt(ty.substring(6, ty.length() - 1).trim())));
        }
        if (ty.startsWith("decimal(") && ty.endsWith(")")) {
            String[] p = ty.substring(8, ty.length() - 1).split(",");
            int scale = p.length > 1 ? Integer.parseInt(p[1].trim()) : 0;
            return j.textNode(scale == 0 ? "0" : "0." + "0".repeat(scale));
        }
        if (ty.startsWith("int") || ty.startsWith("uint")) {
            return j.numberNode(0);
        }
        switch (ty) {
            case "date":
                return j.textNode("1970-01-01");
            case "timestamp":
                return j.textNode("1970-01-01T00:00:00.000000Z");
            case "bool":
                return j.booleanNode(false);
            case "float64":
                return j.numberNode(0.0);
            default:
                JsonNode v = json(ty);
                if (v != null && v.path("enum").isArray() && v.path("enum").size() > 0) {
                    return v.path("enum").get(0).path("name");
                }
                return j.textNode("");
        }
    }

    private static final com.fasterxml.jackson.databind.ObjectMapper MAPPER =
            new com.fasterxml.jackson.databind.ObjectMapper();

    private static JsonNode json(String text) {
        try {
            return MAPPER.readTree(text);
        } catch (java.io.IOException | RuntimeException e) {
            return null;
        }
    }

    /**
     * Whether a value written as type {@code written} reads as type {@code model} under the same
     * field number: the same type, an enum the model's widens (every member, name and stored value,
     * still there), or a reference (its value is the target's path either way).
     */
    public static boolean compatible(String written, String model) {
        if (written.equals(model)) {
            return true;
        }
        JsonNode w = json(written);
        JsonNode m = json(model);
        if (w == null || m == null || !w.isObject() || !m.isObject()) {
            return false;
        }
        if (w.path("enum").isArray() && m.path("enum").isArray()) {
            for (JsonNode a : w.path("enum")) {
                boolean found = false;
                for (JsonNode b : m.path("enum")) {
                    found |= a.path("name").equals(b.path("name"))
                            && a.path("value").equals(b.path("value"));
                }
                if (!found) {
                    return false;
                }
            }
            return true;
        }
        return w.has("ref") && m.has("ref");
    }

    /**
     * The node as this model's layout shows it ({@code spec/sdk-dsl.md} 1): as it is when written
     * with that layout; else its fields read by field number from the writer layout's fields
     * ({@code layouts}, null: none known): a field the writer's layout lacks gets the value the
     * server showed for it or its declared default, a field the model lacks is left out, a field
     * under another name is renamed. A field whose written type conflicts with the model's is a
     * {@link SchemaMismatchException} naming it and both types.
     */
    public JsonNode adapt(JsonNode v, Function<String, List<Numbered>> layouts) {
        String got = v.path("layout").asText("");
        if (got.equals(layout)) {
            return v;
        }
        List<Numbered> written = layouts == null ? null : layouts.apply(got);
        if (written == null) {
            throw new SchemaMismatchException(tpath + ": the node was written with layout " + got
                    + ", whose fields the connection does not know (the generated code has " + layout + ")");
        }
        JsonNode had = v.path("fields");
        ObjectNode out = JsonNodeFactory.instance.objectNode();
        for (Numbered n : numbered) {
            Numbered w = written.stream()
                    .filter(x -> x.number() == n.number())
                    .findFirst()
                    .orElse(null);
            if (w != null) {
                if (!compatible(w.type(), n.type())) {
                    throw new SchemaMismatchException(tpath + "." + n.name() + " (field " + n.number()
                            + "): the node was written with layout " + got + ", where the field is " + w.type()
                            + "; the generated code has " + n.type());
                }
                if (had.has(w.name())) {
                    out.set(n.name(), had.get(w.name()));
                }
            } else {
                out.set(n.name(), had.has(n.name()) ? had.get(n.name()) : defaultOf(n.type()));
            }
        }
        ObjectNode copy = ((ObjectNode) v).deepCopy();
        copy.set("fields", out);
        copy.put("layout", layout);
        return copy;
    }

    private static String nodeName(JsonNode v) {
        return v.path("type").asText("?");
    }

    private static Object read(JsonNode v, JsonNode where, F f, boolean required) {
        JsonNode x = where.get(f.name());
        if (x == null || x.isNull()) {
            if (required) {
                throw new DecodeException(nodeName(v) + "." + f.name() + ": the answer has no field " + f.name()
                        + " (a profile that does not show it: generate the code with that profile)");
            }
            return null;
        }
        Object out = f.conv().apply(x);
        if (out == null) {
            throw new DecodeException(nodeName(v) + "." + f.name() + ": " + x
                    + " is not of the field's type (a masked value: generate the code with the caller's profile)");
        }
        return out;
    }

    private static void readFields(JsonNode v, Map<String, F> defs, Map<String, Object> out) {
        JsonNode fields = v.path("fields");
        for (Map.Entry<String, F> e : defs.entrySet()) {
            F f = e.getValue();
            Object x = read(v, fields, f, f.required());
            if (x == null) {
                continue;
            }
            if (f.cases() != null) {
                F.CaseType c = f.cases().get((String) x);
                if (c == null) {
                    throw new DecodeException(nodeName(v) + "." + f.name() + ": " + x + " is no member");
                }
                Map<String, Object> kw = new HashMap<>();
                readFields(v, c.fields(), kw);
                x = c.make().apply(kw);
            }
            out.put(e.getKey(), x);
        }
    }

    /**
     * The model of a node in the network API's node form, without writer layouts: a node of
     * another layout is a {@link SchemaMismatchException}.
     */
    public M decode(JsonNode v) {
        return decode(v, null);
    }

    /**
     * The model of a node in the network API's node form: checked to be of this type, and read by
     * the layout the generated code knows (a node of another layout through {@link #adapt}).
     */
    public M decode(JsonNode node, Function<String, List<Numbered>> layouts) {
        String got = nodeName(node);
        if (!got.equals(tpath.substring(tpath.lastIndexOf('/') + 1))) {
            throw new DecodeException("a " + got + " node where the generated code reads " + tpath);
        }
        JsonNode v = adapt(node, layouts);
        Map<String, Object> out = new HashMap<>();
        JsonNode key = v.path("key");
        for (Map.Entry<String, F> e : this.key.entrySet()) {
            if (!key.has(e.getValue().name())) {
                throw new DecodeException(got + "." + e.getValue().name() + ": the answer has no key part "
                        + e.getValue().name());
            }
            out.put(e.getKey(), read(v, key, e.getValue(), true));
        }
        if (twin && key.path("~").isTextual()) {
            out.put("ordinal", key.path("~").textValue());
        }
        readFields(v, fields, out);
        if (!children.isEmpty()) {
            JsonNode kids = v.get("children");
            out.put("isTree", kids != null);
            for (Map.Entry<String, Child> e : children.entrySet()) {
                List<Object> list = new ArrayList<>();
                if (kids != null) {
                    ModelType<?> m = e.getValue().model().get();
                    for (JsonNode c : kids.path(e.getValue().type())) {
                        list.add(m.decode(c, layouts));
                    }
                }
                out.put(e.getKey(), List.copyOf(list));
            }
        }
        return make.apply(out);
    }

    /** A record's component by name. */
    static Object component(Object rec, String name) {
        for (RecordComponent c : rec.getClass().getRecordComponents()) {
            if (c.getName().equals(name)) {
                try {
                    return c.getAccessor().invoke(rec);
                } catch (IllegalAccessException | InvocationTargetException e) {
                    throw new IllegalStateException(e);
                }
            }
        }
        throw new IllegalArgumentException(rec.getClass().getName() + " has no component " + name);
    }

    /** Values by the language's names as the network API's {@code fields} (a case with its discriminator). */
    static ObjectNode encode(Map<String, F> defs, Map<String, ?> values, ObjectNode out) {
        for (Map.Entry<String, ?> e : values.entrySet()) {
            F f = defs.get(e.getKey());
            Object x = e.getValue();
            if (f == null || x == null) {
                continue;
            }
            if (f.cases() != null) {
                Case c = (Case) x;
                F.CaseType ct = f.cases().get(c.member());
                out.put(f.name(), c.member());
                Map<String, Object> kw = new HashMap<>();
                for (String p : ct.fields().keySet()) {
                    kw.put(p, component(x, p));
                }
                encode(ct.fields(), kw, out);
            } else {
                out.set(f.name(), Values.toJson(x));
            }
        }
        return out;
    }

    /** The writable components of a model, as {@code fields}. */
    ObjectNode writableFields(M model) {
        Map<String, Object> kw = new HashMap<>();
        for (String p : writable) {
            kw.put(p, component(model, p));
        }
        return encode(decl, kw, JsonNodeFactory.instance.objectNode());
    }
}
