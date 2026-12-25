// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.v2;

import com.fasterxml.jackson.databind.JsonNode;
import com.oliviadb.client.dsl.CanWatch;
import com.oliviadb.client.dsl.ModelType;
import com.oliviadb.client.dsl.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * A watch of API 2, made by the generated {@code watch...} methods (spec sdk-dsl 3.8); {@code V2Db.changes}
 * takes it. The sides of a change are read with the read type of the node's type.
 *
 * @param <C> the sum of the read types of one watched type
 */
public final class Watches<C> implements CanWatch<C> {
    private final Path path;
    private final Map<String, CanWatch.Decoder<? extends C>> reads = new LinkedHashMap<>();

    /**
     * One level of the watched path.
     *
     * @param type the level's type name
     * @param key its key, or null for any node of the level
     */
    public record Level(String type, NodeKey key) {}

    private Watches(Path path) {
        this.path = path;
    }

    /**
     * A watch of the levels, root first; the generated code adds what it reads with {@link #reading}.
     *
     * @param <C> what a side of a change is
     * @param levels the levels
     * @return the watch
     */
    public static <C> Watches<C> of(Level... levels) {
        var parts = new ArrayList<String>();
        for (Level l : levels) {
            parts.add(l.key() == null ? KeyText.encodePart(l.type()) + "/*" : NodeKey.path(List.of(l.key())));
        }
        return new Watches<>(Path.of(String.join("/", parts)));
    }

    /**
     * How a change of a type is read.
     *
     * @param type the type name a change carries
     * @param read the read of its node form
     * @return this
     */
    public Watches<C> reading(String type, Function<JsonNode, ? extends C> read) {
        reads.put(type, (node, layouts) -> read.apply(node));
        return this;
    }

    @Override
    public Path path() {
        return path;
    }

    /** Empty: a watch of API 2 has no models, see {@link #watchDecoders}. */
    @Override
    public Map<String, ModelType<? extends C>> watchTypes() {
        return Map.of();
    }

    @Override
    public Map<String, CanWatch.Decoder<? extends C>> watchDecoders() {
        return reads;
    }
}
