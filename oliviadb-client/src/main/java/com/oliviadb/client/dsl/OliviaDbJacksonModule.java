// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.BeanProperty;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.deser.ContextualDeserializer;
import com.fasterxml.jackson.databind.deser.std.StdDeserializer;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.databind.ser.std.StdSerializer;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Jackson (2.x) support for generated models: a {@link Path} is written as its text
 * ({@code "Customer/C1"}) and read back with {@link Path#of}; a {@link Ref} is written as its key
 * text ({@code "C1"}, null when it holds none) and read back as a {@link Ref}. Without the module
 * Jackson refuses a {@code Path} (no properties) and writes a {@code Ref} as {@code
 * {"text":"C1","none":false}}, which cannot be read back. Register it on the mapper that writes
 * your models:
 *
 * <pre>{@code
 * ObjectMapper mapper = new ObjectMapper().registerModule(new OliviaDbJacksonModule());
 * }</pre>
 *
 * The children of a model ({@link Children}) are a JSON array when the model was read with its
 * subtree and {@code null} when it was not (an empty array would say "no children", which is not
 * known); reading gives back {@link Children#of} for an array and {@link Children#notRead} for
 * {@code null} or a missing member, so a generated model read from a request body
 * ({@code @RequestBody Customer}) is the model that was written. The module is also found by
 * {@code findAndRegisterModules()} ({@code ServiceLoader}). OliviaDB/oliviadb#267.
 *
 * <p>Models are records; {@code Instant}, {@code LocalDate} and {@code BigDecimal} fields are the
 * mapper's own business ({@code jackson-datatype-jsr310} for the dates), as for any record.
 */
public final class OliviaDbJacksonModule extends SimpleModule {
    private static final long serialVersionUID = 1L;

    /** Creates the Jackson 2 module registering serializers and deserializers for OliviaDB value types. */
    public OliviaDbJacksonModule() {
        super("oliviadb");
        addSerializer(Path.class, new StdSerializer<>(Path.class) {
            private static final long serialVersionUID = 1L;

            @Override
            public void serialize(Path v, JsonGenerator g, SerializerProvider p) throws IOException {
                g.writeString(v.text());
            }
        });
        addDeserializer(Path.class, new StdDeserializer<>(Path.class) {
            private static final long serialVersionUID = 1L;

            @Override
            public Path deserialize(JsonParser p, DeserializationContext c) throws IOException {
                return Path.of(p.getValueAsString());
            }
        });
        @SuppressWarnings({"rawtypes", "unchecked"})
        StdSerializer<Ref> ref = new StdSerializer<>(Ref.class) {
            private static final long serialVersionUID = 1L;

            @Override
            public void serialize(Ref v, JsonGenerator g, SerializerProvider p) throws IOException {
                if (v.text().isEmpty()) {
                    g.writeNull();
                } else {
                    g.writeString(v.text());
                }
            }
        };
        addSerializer(Ref.class, ref);
        @SuppressWarnings("rawtypes")
        StdDeserializer<Ref> refIn = new StdDeserializer<>(Ref.class) {
            private static final long serialVersionUID = 1L;

            @Override
            public Ref<?> deserialize(JsonParser p, DeserializationContext c) throws IOException {
                return new Ref<>(p.getValueAsString());
            }

            @Override
            public Ref<?> getNullValue(DeserializationContext c) {
                return null;
            }
        };
        addDeserializer(Ref.class, refIn);
        @SuppressWarnings("rawtypes")
        StdSerializer<Children> children = new StdSerializer<>(Children.class) {
            private static final long serialVersionUID = 1L;

            @Override
            public void serialize(Children v, JsonGenerator g, SerializerProvider p) throws IOException {
                if (!v.isRead() && !v.isCut()) {
                    g.writeNull();
                    return;
                }
                g.writeStartArray();
                for (Object child : v) {
                    p.defaultSerializeValue(child, g);
                }
                g.writeEndArray();
            }
        };
        addSerializer(Children.class, children);
        addDeserializer(Children.class, new ChildrenDeserializer(null));
    }

    /** Reads the array of children as the element type of the property's {@code Children<T>}. */
    private static final class ChildrenDeserializer extends StdDeserializer<Children<?>>
            implements ContextualDeserializer {
        private static final long serialVersionUID = 1L;

        private final transient JavaType element;

        @SuppressWarnings({"unchecked", "rawtypes"})
        ChildrenDeserializer(JavaType element) {
            super((Class) Children.class);
            this.element = element;
        }

        @Override
        public JsonDeserializer<?> createContextual(DeserializationContext c, BeanProperty property) {
            JavaType type = c.getContextualType();
            JavaType of = type == null ? null : type.containedType(0);
            return new ChildrenDeserializer(of == null ? c.constructType(Object.class) : of);
        }

        @Override
        public Children<?> deserialize(JsonParser p, DeserializationContext c) throws IOException {
            if (!p.isExpectedStartArrayToken()) {
                return (Children<?>) c.handleUnexpectedToken(Children.class, p);
            }
            JsonDeserializer<Object> each =
                    c.findContextualValueDeserializer(element == null ? c.constructType(Object.class) : element, null);
            List<Object> items = new ArrayList<>();
            while (p.nextToken() != JsonToken.END_ARRAY) {
                if (p.currentToken() == JsonToken.VALUE_NULL) {
                    c.reportInputMismatch(Children.class, "a child is null");
                }
                items.add(each.deserialize(p, c));
            }
            return Children.of(items);
        }

        @Override
        public Children<?> getNullValue(DeserializationContext c) {
            return Children.notRead();
        }
    }
}
