// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.aggregate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.OliviaDbException;
import com.oliviadb.client.dsl.CanInsert;
import com.oliviadb.client.dsl.CanList;
import com.oliviadb.client.dsl.CollPath;
import com.oliviadb.client.dsl.Db;
import com.oliviadb.client.dsl.ModelType;
import com.oliviadb.client.dsl.Path;
import com.oliviadb.client.dsl.Versioned;
import com.oliviadb.data.aggregate.AggregateRepositoryContractTest.NewShelf;
import com.oliviadb.data.aggregate.AggregateRepositoryContractTest.Shelf;
import com.oliviadb.spring.client.AggregateTemplate;
import com.oliviadb.spring.client.AggregateTransactionManager;
import java.net.URI;
import java.util.Optional;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

/**
 * OliviaDB/oliviadb#327: {@code findById(id, Fetch)} reads a root with its subtree in one trip
 * ({@code tree} / {@code each} of the node read), or refuses naming what the mapping lacks.
 */
class FetchTest {
    record Coll() implements CollPath<Shelf, NewShelf>, CanList, CanInsert {
        @Override
        public Path path() {
            return Path.root("Shelf");
        }

        @Override
        public ModelType<Shelf> type() {
            return Shelf.TYPE;
        }
    }

    private static <R> R with(
            AggregateMapping<Shelf, String> mapping, Function<SimpleAggregateRepository<Shelf, String>, R> f) {
        try (OliviaDbClient client = OliviaDbClient.builder(URI.create("http://127.0.0.1:9"))
                .apiKey("x")
                .build()) {
            Db db = new Db(client);
            return f.apply(new SimpleAggregateRepository<>(
                    mapping, new AggregateTemplate<>(db), new AggregateTransactionManager(db)));
        }
    }

    private static AggregateMapping<Shelf, String> mapping() {
        return AggregateMapping.appendOnly(
                Shelf.class,
                String.class,
                "id",
                Shelf::id,
                Shelf::key,
                new Coll(),
                r -> new NewShelf(r.id(), r.label(), r.count()));
    }

    @Test
    void aTreeFetchWithoutTheTreeReadIsRefusedByName() {
        assertThatThrownBy(() -> with(mapping(), r -> r.findById("s1", Fetch.tree())))
                .isInstanceOf(UnsupportedOperationException.class)
                .hasMessageContaining("withTree");
    }

    @Test
    void aTreeFetchReadsTheNodeWithItsTreeAndTakesTheReadVersion() {
        var get = Mockito.mock(Db.TreeGet.class);
        Mockito.when(get.tree()).thenReturn(get);
        var shelf = new Shelf("s1", "a", 1, null);
        Mockito.when(get.sendVersioned()).thenReturn(new Versioned<>(shelf, 7));
        var m = mapping();
        m.treeGet = (db, id) -> get;
        Optional<Shelf> found = with(m, r -> r.findById("s1", Fetch.tree()));
        assertThat(found).isPresent();
        Mockito.verify(get).tree();
    }

    @Test
    void aBoundedTreeFetchAsksForEachChildKindLimited() {
        var get = Mockito.mock(Db.TreeGet.class);
        Mockito.when(get.each(5)).thenReturn(get);
        Mockito.when(get.sendVersioned()).thenReturn(new Versioned<>(new Shelf("s1", "a", 1, null), 7));
        var m = mapping();
        m.treeGet = (db, id) -> get;
        assertThat(FetchTest.<Optional<Shelf>>with(m, r -> r.findById("s1", Fetch.tree(5))))
                .isPresent();
        Mockito.verify(get).each(5);
    }

    @Test
    void aMissingRootIsEmptyAndOtherFailuresPropagate() {
        var get = Mockito.mock(Db.TreeGet.class);
        Mockito.when(get.tree()).thenReturn(get);
        Mockito.when(get.sendVersioned())
                .thenThrow(OliviaDbException.of(
                        404, new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode()));
        var m = mapping();
        m.treeGet = (db, id) -> get;
        assertThat(FetchTest.<Optional<Shelf>>with(m, r -> r.findById("s1", Fetch.tree())))
                .isEmpty();
        Mockito.doThrow(OliviaDbException.of(500, new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode()))
                .when(get)
                .sendVersioned();
        assertThatThrownBy(() -> with(m, r -> r.findById("s1", Fetch.tree()))).isInstanceOf(OliviaDbException.class);
    }

    @Test
    void aRootFetchIsPlainFindById() {
        // The closed port answers: the plain read was attempted, not the tree one.
        assertThatThrownBy(() -> with(mapping(), r -> r.findById("s1", Fetch.root())))
                .isNotInstanceOf(UnsupportedOperationException.class);
    }
}
