<!-- SPDX-License-Identifier: Apache-2.0 -->
# LangChain4j adapter

Keep a LangChain4j conversation in OliviaDB's agent state. The adapter implements
`ChatMemoryStore` and also offers an `EmbeddingStore` for vectors. If you want
the agent to call OliviaDB's full memory API, use [MCP](https://docs.olivia-db.com/mcp/).

## Install

Add the adapter to your Maven dependencies; it brings the matching OliviaDB client:

```xml
<dependency>
  <groupId>com.olivia-db</groupId>
  <artifactId>oliviadb-langchain4j</artifactId>
  <version>0.7.1</version>
</dependency>
```

The module tests use LangChain4j 1.24.1.

## Read and write a conversation

A server from the core image (`docker run -d -p 8443:8443 -v oliviadb-data:/data
ghcr.io/oliviadb/oliviadb`), an API key with the `read` and `write` scopes in `OLIVIADB_API_KEY` and
the server's certificate in `oliviadb-ca.pem` (`docker cp <container>:/data/tls/server.pem
oliviadb-ca.pem`). `Example.java`:

```java
import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.langchain4j.OliviaDbChatMemoryStore;
import dev.langchain4j.data.message.UserMessage;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

public class Example {
    public static void main(String[] args) {
        try (var client = OliviaDbClient.builder(URI.create("https://localhost:8443"))
                .apiKey(System.getenv("OLIVIADB_API_KEY"))
                .caFile(Path.of("oliviadb-ca.pem"))
                .build()) {
            var store = new OliviaDbChatMemoryStore(client);
            var id = UUID.randomUUID().toString();
            store.updateMessages(id, List.of(UserMessage.from("Use email receipts.")));
            System.out.println(store.getMessages(id));
            store.deleteMessages(id);
        }
    }
}
```

The [integration test](src/test/java/com/oliviadb/langchain4j/OliviaDbChatMemoryStoreTest.java)
runs this write/read/delete against the test server and verifies the returned message.
Pass the store to `MessageWindowChatMemory.builder().chatMemoryStore(store)` to use
the library-managed window.

> **Ask your agent:** Wire this store to our agent and test that a fresh instance
> can resume a conversation using the same id, and that a chat of 1,200 messages of
> 1,000 characters is stored and read back whole.

**One document per message.** A chat is stored in the namespace `[...namespace, memoryId]`, one
document per message under a counter key (`000000000001`, ...), so a chat can be longer than the
server's request body limit (1 MiB; a single message still has to fit it). `updateMessages` gets the
whole list, as `ChatMemoryStore` defines, and writes only what changed: an added message is one
write, a window that drops the oldest message is one delete and one write, and a change in the
middle rewrites the list. A chat has one writer at a time. A chat stored as one document by earlier
versions (key = memory id in the namespace itself) is still read and is replaced at the next update.

## Async methods and removal

`OliviaDbChatMemoryStore` implements the `CompletableFuture` methods LangChain4j 1.24 calls for AI Service
methods that return one (`getMessagesAsync`, `updateMessagesAsync`, `deleteMessagesAsync`); each runs the blocking
call on the common pool. A null or blank memory id is an `IllegalArgumentException`, and the id is keyed as text
(42 and "42" are one chat). `OliviaDbEmbeddingStore.removeAll` with no ids does nothing and `remove` of a null or
blank id is an `IllegalArgumentException`.

## Switches and limits

Supply a separate namespace via the constructor to isolate applications; remove
the store from the chat memory builder to stop using it. The adapter persists
messages and vectors; it does not expose aggregates, watches or subject erasure.
