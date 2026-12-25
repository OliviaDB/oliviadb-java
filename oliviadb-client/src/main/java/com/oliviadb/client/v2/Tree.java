// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.v2;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/**
 * A node and what is under it, read from one state ({@code V2Db.getTree}, spec {@code sdk-dsl.md} 3.6).
 *
 * @param value the node with what is under it, as the generated subtree record holds it
 * @param version the version of the state the whole tree was read from
 * @param cuts the listings the server cut ({@code each}, or more than 1000 nodes): the listing's path and where it
 *     goes on
 * @param <T> the subtree type
 */
public record Tree<T>(T value, Version version, Map<String, String> cuts) {
    /**
     * Whether the tree holds everything under its node that was asked for.
     *
     * @return true when nothing was cut
     */
    public boolean complete() {
        return cuts.isEmpty();
    }

    /**
     * What the tree left out of {@code listing} (a generated {@code list...} under a node of the tree), as a listing
     * that starts behind the last node the tree holds; empty when the tree holds all of it. It is read at the tree's
     * state; without {@code as_of allowed} as the data are now, and its page says so.
     *
     * @param listing the listing
     * @param <M> what it lists
     * @param <B> what its bounds take
     * @param <C> what its condition takes
     * @return the rest of the listing
     */
    public <M, B, C extends Cond> Optional<Listing<M, B, C>> rest(Listing<M, B, C> listing) {
        return listing.rest(cuts, version);
    }

    /**
     * Used by generated code: the nodes of the type {@code leaf} under {@code node} of a tree answer.
     *
     * @param node the node of the answer
     * @param leaf the child type's name
     * @param read the generated read
     * @param <T> the child type
     * @return the children, in the answer's order
     */
    public static <T> List<T> under(JsonNode node, String leaf, Function<JsonNode, T> read) {
        var out = new ArrayList<T>();
        node.path("children").path(leaf).forEach(n -> out.add(read.apply(n)));
        return List.copyOf(out);
    }
}
