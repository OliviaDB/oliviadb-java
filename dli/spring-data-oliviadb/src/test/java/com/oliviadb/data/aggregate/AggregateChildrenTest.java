// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.aggregate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.oliviadb.client.dsl.CanDelete;
import com.oliviadb.client.dsl.CanGet;
import com.oliviadb.client.dsl.CanInsert;
import com.oliviadb.client.dsl.CanList;
import com.oliviadb.client.dsl.CanPut;
import com.oliviadb.client.dsl.CanUpdate;
import com.oliviadb.client.dsl.Children;
import com.oliviadb.client.dsl.CollPath;
import com.oliviadb.client.dsl.FieldType;
import com.oliviadb.client.dsl.ModelType;
import com.oliviadb.client.dsl.NodePath;
import com.oliviadb.client.dsl.Patch;
import com.oliviadb.client.dsl.Path;
import com.oliviadb.spring.client.AggregateTemplate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.dao.InvalidDataAccessApiUsageException;

/**
 * OliviaDB/oliviadb#250: {@code save} of a new entity inserts the whole aggregate (the root, then
 * the children the model holds) or refuses; it never writes the root alone and drops the rest.
 * Spring Data Commons, "Entity State Detection Strategies": a new entity is inserted.
 */
class AggregateChildrenTest {
    record Item(String sku, int qty) {}

    record NewItem(String sku, int qty) {}

    record Order(String id, String note, Children<Item> items) {
        static final ModelType<Order> TYPE = ModelType.<Order>of("Order", "sha256:0000")
                .key("id", FieldType.string(8))
                .field(1, "note", FieldType.string(20))
                .child("items", "Item", () -> null)
                .build(r -> new Order(r.str("id"), r.str("note"), r.list("items")));
    }

    record NewOrder(String id, String note) {}

    record OrderNode(Path path) implements NodePath<Order>, CanGet, CanUpdate<Patch>, CanDelete {
        @Override
        public ModelType<Order> type() {
            return Order.TYPE;
        }

        @Override
        public Patch patch() {
            return new Patch() {};
        }
    }

    record OrderColl() implements CollPath<Order, NewOrder>, CanList, CanInsert, CanPut {
        @Override
        public Path path() {
            return Path.root("Order");
        }

        @Override
        public ModelType<Order> type() {
            return Order.TYPE;
        }
    }

    private static AggregateMapping<Order, String> mapping() {
        return AggregateMapping.of(
                Order.class,
                String.class,
                "id",
                Order::id,
                id -> new OrderNode(Path.root("Order").level(Path.levelOf(id))),
                new OrderColl(),
                o -> new NewOrder(o.id(), o.note()));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static List<Object> inserted(AggregateTemplate<?> t, Runnable run) {
        var nodes = new ArrayList<Object>();
        Mockito.doAnswer(call -> nodes.add(call.getArgument(1)))
                .when(t)
                .insert((CollPath & CanInsert) Mockito.any(), Mockito.any());
        run.run();
        return nodes;
    }

    @Test
    void theChildrenAreInsertedAfterTheRoot() {
        var t = Mockito.mock(AggregateTemplate.class);
        var m = mapping().withChildren((tpl, o) -> {
            for (Item i : o.items()) {
                tpl.insert(new ItemColl(Path.root("Order").level(o.id()).child("Item")), new NewItem(i.sku(), i.qty()));
            }
        });
        var order = new Order("O1", "n", Children.of(List.of(new Item("a", 1), new Item("b", 2))));
        var nodes = inserted(t, () -> m.insert.accept(t, order));
        assertThat(nodes).containsExactly(new NewOrder("O1", "n"), new NewItem("a", 1), new NewItem("b", 2));
    }

    @Test
    void withoutAWriterAnEntityThatHoldsChildrenIsRefusedAndNothingIsWritten() {
        var t = Mockito.mock(AggregateTemplate.class);
        var m = mapping();
        var order = new Order("O1", "n", Children.of(List.of(new Item("a", 1))));
        var nodes = new ArrayList<Object>();
        assertThatThrownBy(() -> nodes.addAll(inserted(t, () -> m.insert.accept(t, order))))
                .isInstanceOf(InvalidDataAccessApiUsageException.class)
                .hasMessageContaining("Order.items");
        Mockito.verify(t, Mockito.never()).insert(Mockito.any(), Mockito.any());
    }

    @Test
    void anEntityWithoutChildrenIsInsertedAsBefore() {
        var t = Mockito.mock(AggregateTemplate.class);
        var order = new Order("O1", "n", Children.of(List.of()));
        assertThat(inserted(t, () -> mapping().insert.accept(t, order))).containsExactly(new NewOrder("O1", "n"));
    }

    @Test
    void aTypeTheProfileCannotInsertIsRefusedWhenTheModelHoldsAny() {
        AggregateMapping.refuseChildren("Order/Tag", List.of());
        assertThatThrownBy(() -> AggregateMapping.refuseChildren("Order/Tag", List.of("x")))
                .isInstanceOf(InvalidDataAccessApiUsageException.class)
                .hasMessageContaining("Order/Tag");
    }

    record ItemColl(Path path) implements CollPath<Item, NewItem>, CanInsert {
        @Override
        public ModelType<Item> type() {
            return null;
        }
    }
}
