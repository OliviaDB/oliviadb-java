// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.deser.std.StdDeserializer;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.databind.ser.std.StdSerializer;
import java.io.IOException;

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
 * Models are records; {@code Instant}, {@code LocalDate} and {@code BigDecimal} fields are the
 * mapper's own business ({@code jackson-datatype-jsr310} for the dates), as for any record.
 */
public final class OliviaDbJacksonModule extends SimpleModule {
    private static final long serialVersionUID = 1L;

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
            private static final long serialVersionUID = 1L;

            @Override
            public Ref<?> deserialize(JsonParser p, DeserializationContext c) throws IOException {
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
