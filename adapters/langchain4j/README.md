<!-- SPDX-License-Identifier: Apache-2.0 -->
# LangChain4j adapter

Keep a LangChain4j conversation in OliviaDB's agent state. The adapter implements
`ChatMemoryStore` and also offers an `EmbeddingStore` for vectors. If you want
the agent to call OliviaDB's full memory API, use [MCP](https://docs.olivia-db.com/mcp/).

## Install

Add `com.olivia-db:oliviadb-langchain4j:0.4.0` to your Maven dependencies.
Use a matching OliviaDB client. The module tests use LangChain4j 1.24.1.

## Read and write a conversation

Create an `OliviaDbClient` with the server's URL, trusted CA and an API key with
read and memory profiles. With that `client`:

```java
import com.oliviadb.langchain4j.OliviaDbChatMemoryStore;
import dev.langchain4j.data.message.UserMessage;
import java.util.List;
import java.util.UUID;

// Inside a method:
var store = new OliviaDbChatMemoryStore(client);
var id = UUID.randomUUID().toString();
store.updateMessages(id, List.of(UserMessage.from("Use email receipts.")));
System.out.println(store.getMessages(id));
store.deleteMessages(id);
```

The [integration test](src/test/java/com/oliviadb/langchain4j/OliviaDbChatMemoryStoreTest.java)
runs this write/read/delete against the test server and verifies the returned message.
Pass the store to `MessageWindowChatMemory.builder().chatMemoryStore(store)` to use
the library-managed window.

> **Ask your agent:** Wire this store to our agent and test that a fresh instance
> can resume a conversation using the same id.

## Switches and limits

Supply a separate namespace via the constructor to isolate applications; remove
the store from the chat memory builder to stop using it. The adapter persists
messages and vectors; it does not expose aggregates, watches or subject erasure.
