// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import com.oliviadb.client.dsl.Children;
import com.oliviadb.client.dsl.Path;
import com.oliviadb.client.dsl.Ref;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.core.JsonGenerator;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.BeanProperty;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.deser.std.StdDeserializer;
import tools.jackson.databind.module.SimpleModule;
import tools.jackson.databind.ser.std.StdSerializer;

/**
 * The Jackson 3 ({@code tools.jackson}) form of {@link com.oliviadb.client.dsl.OliviaDbJacksonModule},
 * which is Jackson 2's: a {@link Path} is written as its text ({@code "Customer/C1"}), a {@link
 * Ref} as its key text ({@code "C1"}, null when it holds none), and both are read back. Spring Boot
 * 4 uses Jackson 3 for its {@code JsonMapper}; the starter registers this module as a bean, so the
 * mapper writes generated models without further setup (OliviaDB/oliviadb#112). The children of a
 * model are an array when it was read with its subtree and {@code null} when it was not, and are read
 * back the same way, so that {@code @RequestBody Customer} works (OliviaDB/oliviadb#267).
 */
public final class OliviaDbJackson3Module extends SimpleModule {
    private static final long serialVersionUID = 1L;

    /** Creates the Jackson 3 module registering serializers and deserializers for OliviaDB value types. */
    public OliviaDbJackson3Module() {
        super("oliviadb");
        addSerializer(Path.class, new StdSerializer<>(Path.class) {
            @Override
            public void serialize(Path v, JsonGenerator g, SerializationContext c) {
                g.writeString(v.text());
            }
        });
        addDeserializer(Path.class, new StdDeserializer<>(Path.class) {
            @Override
            public Path deserialize(JsonParser p, DeserializationContext c) {
                return Path.of(p.getValueAsString());
            }
        });
        @SuppressWarnings("rawtypes")
        StdSerializer<Ref> ref = new StdSerializer<>(Ref.class) {
            @Override
            public void serialize(Ref v, JsonGenerator g, SerializationContext c) {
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
            @Override
            public Ref<?> deserialize(JsonParser p, DeserializationContext c) {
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
            @Override
            public void serialize(Children v, JsonGenerator g, SerializationContext c) {
                if (!v.isRead() && !v.isCut()) {
                    g.writeNull();
                    return;
                }
                g.writeStartArray();
                for (Object child : v) {
                    c.writeValue(g, child);
                }
                g.writeEndArray();
            }
        };
        addSerializer(Children.class, children);
        addDeserializer(Children.class, new ChildrenDeserializer(null));
    }

    /** Reads the array of children as the element type of the property's {@code Children<T>}. */
    private static final class ChildrenDeserializer extends StdDeserializer<Children<?>> {
        private final JavaType element;

        @SuppressWarnings({"unchecked", "rawtypes"})
        ChildrenDeserializer(JavaType element) {
            super((Class) Children.class);
            this.element = element;
        }

        @Override
        public ValueDeserializer<?> createContextual(DeserializationContext c, BeanProperty property) {
            JavaType type = c.getContextualType();
            JavaType of = type == null ? null : type.containedType(0);
            return new ChildrenDeserializer(of == null ? c.constructType(Object.class) : of);
        }

        @Override
        public Children<?> deserialize(JsonParser p, DeserializationContext c) {
            if (!p.isExpectedStartArrayToken()) {
                return (Children<?>) c.handleUnexpectedToken(Children.class, p);
            }
            ValueDeserializer<Object> each =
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
