// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.aggregate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.dsl.Db;
import com.oliviadb.data.aggregate.AggregateRepositoryContractTest.NewShelf;
import com.oliviadb.data.aggregate.AggregateRepositoryContractTest.Shelf;
import com.oliviadb.data.aggregate.AggregateRepositoryContractTest.ShelfColl;
import com.oliviadb.spring.client.AggregateTemplate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageRequest;

/**
 * OliviaDB/oliviadb#359 (java 17): {@code count()} and the total of {@code findAll(Pageable)} are
 * the server's count of the listing (spec {@code native-protocol.md} 4.6, {@code count=true}), not
 * a read of every root; the window stops reading when it is full.
 */
class RootCountTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private final List<String> requests = new ArrayList<>();

    private SimpleAggregateRepository<Shelf, String> repo() {
        OliviaDbClient client = mock(OliviaDbClient.class);
        when(client.request(eq("GET"), anyString(), any())).thenAnswer(i -> {
            String path = i.getArgument(1);
            requests.add(path);
            ObjectNode out = JSON.createObjectNode();
            out.put("version", "12");
            if (path.contains("count=true")) {
                out.put("count", 3);
                out.putNull("next");
                return out;
            }
            var nodes = out.putArray("nodes");
            for (String id : List.of("a", "b", "c")) {
                ObjectNode n = nodes.addObject();
                n.put("path", "Shelf/" + id);
                n.put("type", "Shelf");
                n.putObject("key").put("id", id);
                n.putObject("fields").put("label", "L").put("count", 7);
                n.put("layout", Shelf.TYPE.layout());
                n.put("version", "9");
            }
            out.putNull("next");
            return out;
        });
        var mapping = AggregateMapping.of(
                Shelf.class,
                String.class,
                "id",
                Shelf::id,
                Shelf::key,
                new ShelfColl(),
                row -> new NewShelf(row.id(), row.label(), row.count()));
        return new SimpleAggregateRepository<>(mapping, new AggregateTemplate<>(new Db(client)), null);
    }

    @Test
    void countReadsNoRoot() {
        assertThat(repo().count()).isEqualTo(3);
        assertThat(requests).hasSize(1).allMatch(r -> r.contains("count=true"));
    }

    @Test
    void thePageTotalIsTheServersCount() {
        var page = repo().findAll(PageRequest.of(0, 2));
        assertThat(page.getContent()).extracting(Shelf::id).containsExactly("a", "b");
        assertThat(page.getTotalElements()).isEqualTo(3);
        assertThat(requests.stream().filter(r -> r.contains("count=true"))).hasSize(1);
    }
}
