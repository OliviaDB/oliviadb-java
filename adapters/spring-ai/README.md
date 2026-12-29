<!-- SPDX-License-Identifier: Apache-2.0 -->
# Spring AI adapter

Persist Spring AI conversations in OliviaDB's agent state. This adapter implements
`ChatMemoryRepository` (deprecated for removal in Spring AI 2.1) and `SessionRepository` (its replacement), and also provides a `VectorStore`. Use
[MCP](https://docs.olivia-db.com/mcp/) when a model should directly call OliviaDB
tools instead.

## Install

Add the adapter to your Maven dependencies; it brings the matching OliviaDB client:

```xml
<dependency>
  <groupId>com.olivia-db</groupId>
  <artifactId>oliviadb-spring-ai</artifactId>
  <version>0.7.1</version>
</dependency>
```

The module tests use Spring AI 2.1.0.

## Read and write a conversation

A server from the core image (`docker run -d -p 8443:8443 -v oliviadb-data:/data
ghcr.io/oliviadb/oliviadb`), an API key with the `read` and `write` scopes in `OLIVIADB_API_KEY` and
the server's certificate in `oliviadb-ca.pem` (`docker cp <container>:/data/tls/server.pem
oliviadb-ca.pem`). `Example.java`:

```java
import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.springai.OliviaDbChatMemoryRepository;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.springframework.ai.chat.messages.UserMessage;

public class Example {
    public static void main(String[] args) {
        try (var client = OliviaDbClient.builder(URI.create("https://localhost:8443"))
                .apiKey(System.getenv("OLIVIADB_API_KEY"))
                .caFile(Path.of("oliviadb-ca.pem"))
                .build()) {
            var repository = new OliviaDbChatMemoryRepository(client);
            var id = UUID.randomUUID().toString();
            repository.saveAll(id, List.of(new UserMessage("Use email receipts.")));
            System.out.println(repository.findByConversationId(id).get(0).getText());
            repository.deleteByConversationId(id);
        }
    }
}
```

The [integration test](src/test/java/com/oliviadb/springai/OliviaDbSpringAiTest.java)
runs this sequence against the test server and verifies the returned message.
Supply the repository to `MessageWindowChatMemory.builder().chatMemoryRepository(repository)`
for a bounded message window.

## Sessions (Spring AI 2.1 `SessionRepository`)

`ChatMemoryRepository`, `MessageWindowChatMemory` and `MessageChatMemoryAdvisor` are deprecated for
removal in Spring AI 2.1; `spring-ai-session`'s `SessionRepository` replaces them. Add
`org.springframework.ai:spring-ai-session` (a dependency of this module) and give the repository to
`DefaultSessionService`:

```java
var sessions = new OliviaDbSessionRepository(client);   // or (client, List.of("my-app", "sessions"))
sessions.save(Session.builder().id("s1").metadata(SessionAttributes.PRINCIPAL_NAME, "alice").build());
sessions.appendEvent(SessionEvent.builder().sessionId("s1").message(new UserMessage("hi")).build());
var events = sessions.findEvents("s1", EventFilter.all());
```

Each session is a document with its sequence counter and event version; every change of it is a
compare-and-set on the document, which is what makes `saveIfAbsent` and `appendEvents(..., expectedVersion)`
atomic (two writers with one version: exactly one wins). Events are one document each, in order;
an id is claimed first, so a retried `appendEvent` is a no-op. `findByMetadata` is answered for every
metadata entry whose value is a string, number or boolean (compared as text); `deleteExpiredSessions`
reads the sessions' expiry. Event ids are unique per session. The version advances when the events'
sequence range is reserved, before the event documents are written, so a reader may briefly see the
new version without the events. When a write fails after that (an event over the 1 MiB document limit, a
dropped connection), the append deletes what it wrote and gives the range back: the version is as before and
the same call can be made again (`appendEvents` is all or nothing; a retried `appendEvent` stores the event or
fails again, and a claim of an id whose event was never stored is taken over by the retry). The undoing is
best effort: if another append reserved a range after this one meanwhile the range stays a gap and the
version stays moved, and if the connection stays down while it runs, what it could not delete is left.
It runs Spring AI's own contract suite
(`AbstractSessionRepositoryContractTests`, 56 tests) in
[OliviaDbSessionRepositoryContractTest](src/test/java/com/oliviadb/springai/OliviaDbSessionRepositoryContractTest.java).
It needs a server that shows a value with its own version (the fix of OliviaDB/oliviadb#411 in
`state_get`, after 0.5.5).

> **Ask your agent:** Configure our Spring AI chat memory to use the repository
> and verify that another process can read the same conversation.

## Vector store: `upsert` and a query vector

`OliviaDbVectorStore.upsert(List<EmbeddedDocument>)` stores documents with a vector the caller computed,
replacing by id (text, metadata and vector). A batch whose vectors have different lengths, or a length other
than the `EmbeddingModel`'s, is refused before anything is written. `similaritySearch(float[] queryEmbedding,
SearchRequest)` ranks by that embedding (the request's query text is not used), filtered and cut by the request;
with an `EmbeddingModel` the query must have its dimension, else `IllegalArgumentException`.

```java
store.upsert(List.of(new EmbeddedDocument(new Document("d1", "refund policy", Map.of()), vector)));
List<Document> hits = store.similaritySearch(queryVector, SearchRequest.builder().topK(5).build());
```

Chat memory (`OliviaDbChatMemoryRepository`) refuses a null or blank conversation id and does not store tool
responses and tool-calling assistant messages, which could not be read back.

## Switches and limits

Choose an application namespace when creating the repository and an embedding
model when creating a vector store that embeds on the client. Without an
embedding model, `OliviaDbVectorStore` uses OliviaDB's text ranking and scales
scores against the best hit of the search (`0.0` to `1.0`) when applying
`similarityThreshold`. Remove the adapter
from your Spring configuration to stop using it. This is state persistence, not
business-data access or a subject-erasure workflow.

## Failed and parallel saves

`saveAll` writes a new generation and then moves the pointer. A save that fails before the pointer removes its own generation. Parallel saves of one conversation leave the generations of the others; a later `saveAll` removes those older than `orphanGrace(Duration)` (default 5 minutes).
