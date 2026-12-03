<!-- SPDX-License-Identifier: Apache-2.0 -->
# oliviadb-client

The Java client of [OliviaDB](https://olivia-db.com/)'s network API: agent memory (remember,
recall), agent state, paths, native aggregates, change streams, with failover to the primary
of a high-availability pair; and the native protocol (`NativeClient`: one connection, many
requests from several threads, rows decoded only when a field is read). Java 17 or later.

## Install

```xml
<dependency>
  <groupId>com.olivia-db</groupId>
  <artifactId>oliviadb-client</artifactId>
  <version>0.1.0</version>
</dependency>
```

## Example

A server from the core image (`docker run -d -p 8443:8443 -v oliviadb-data:/data
ghcr.io/oliviadb/oliviadb`), its API key in `OLIVIADB_API_KEY`, its certificate in a trust
store the JVM uses (`-Djavax.net.ssl.trustStore=...`, or the builder's `.sslContext(...)`):

```java
import com.oliviadb.client.Fact;
import com.oliviadb.client.OliviaDbClient;
import java.net.URI;
import java.util.List;

public class QuickStart {
    public static void main(String[] args) {
        OliviaDbClient db = OliviaDbClient.builder(URI.create("https://localhost:8443"))
                .apiKey(System.getenv("OLIVIADB_API_KEY"))
                .build();
        db.remember("t1", "Ann works at Acme.", "ann-1", List.of("Ann"), List.of(new Fact("Ann", "employer", "Acme")));
        System.out.println(db.recall("Where does Ann work?", 300).text());
    }
}
```

## Links

* Documentation: <https://docs.olivia-db.com/>
* Repository: <https://github.com/OliviaDB/oliviadb-java>

Licence: Apache-2.0.
