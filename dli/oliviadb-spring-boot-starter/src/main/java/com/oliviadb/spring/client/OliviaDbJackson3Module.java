// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import com.oliviadb.client.dsl.Path;
import com.oliviadb.client.dsl.Ref;
import tools.jackson.core.JsonGenerator;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.deser.std.StdDeserializer;
import tools.jackson.databind.module.SimpleModule;
import tools.jackson.databind.ser.std.StdSerializer;

/**
 * The Jackson 3 ({@code tools.jackson}) form of {@link com.oliviadb.client.dsl.OliviaDbJacksonModule},
 * which is Jackson 2's: a {@link Path} is written as its text ({@code "Customer/C1"}), a {@link
 * Ref} as its key text ({@code "C1"}, null when it holds none), and both are read back. Spring Boot
 * 4 uses Jackson 3 for its {@code JsonMapper}; the starter registers this module as a bean, so the
 * mapper writes generated models without further setup (OliviaDB/oliviadb#112).
 */
public final class OliviaDbJackson3Module extends SimpleModule {
    private static final long serialVersionUID = 1L;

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
                if (v.isNone()) {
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
                return new Ref<>("");
            }
        };
        addDeserializer(Ref.class, refIn);
    }
}
