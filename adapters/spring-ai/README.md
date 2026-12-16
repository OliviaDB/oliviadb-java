<!-- SPDX-License-Identifier: Apache-2.0 -->
# Spring AI adapter

Persist Spring AI conversations in OliviaDB's agent state. This adapter implements
`ChatMemoryRepository` and also provides a `VectorStore`. Use
[MCP](https://docs.olivia-db.com/mcp/) when a model should directly call OliviaDB
tools instead.

## Install

Add `com.olivia-db:oliviadb-spring-ai:0.5.4` to your Maven dependencies.
Use a matching OliviaDB client. The module tests use Spring AI 2.1.0.

## Read and write a conversation

Create an `OliviaDbClient` with the server's URL, trusted CA and an API key with
read and memory profiles. With that `client`:

```java
import com.oliviadb.springai.OliviaDbChatMemoryRepository;
import java.util.List;
import java.util.UUID;
import org.springframework.ai.chat.messages.UserMessage;

// Inside a method:
var repository = new OliviaDbChatMemoryRepository(client);
var id = UUID.randomUUID().toString();
repository.saveAll(id, List.of(new UserMessage("Use email receipts.")));
System.out.println(repository.findByConversationId(id).get(0).getText());
repository.deleteByConversationId(id);
```

The [integration test](src/test/java/com/oliviadb/springai/OliviaDbSpringAiTest.java)
runs this sequence against the test server and verifies the returned message.
Supply the repository to `MessageWindowChatMemory.builder().chatMemoryRepository(repository)`
for a bounded message window.

> **Ask your agent:** Configure our Spring AI chat memory to use the repository
> and verify that another process can read the same conversation.

## Switches and limits

Choose an application namespace when creating the repository and an embedding
model when creating a vector store that embeds on the client. Without an
embedding model, `OliviaDbVectorStore` uses OliviaDB's text ranking and scales
scores against the best hit of the search (`0.0` to `1.0`) when applying
`similarityThreshold`. Remove the adapter
from your Spring configuration to stop using it. This is state persistence, not
business-data access or a subject-erasure workflow.
