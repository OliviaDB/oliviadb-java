<!-- SPDX-License-Identifier: Apache-2.0 -->
# Spring Data OliviaDB

This page covers DL/I. For Spring Data repositories over the typed network
client, see [Typed aggregates in Spring](spring-aggregates.md#spring-data-repositories).

Hierarchic records as aggregates, with Spring Data repositories. Module `spring-data-oliviadb`
(`com.olivia-db:spring-data-oliviadb`, with `oliviadb-spring-boot-starter`); the full description is in
[java.md](java.md#spring-data-oliviadb).

Add `com.olivia-db:oliviadb-dli-mapping` (the same version) yourself: it brings the DL/I system with its native
libraries, and the module depends on it only optionally, so that an application with typed aggregates alone does not
ship them.

```java
@Segment(name = "CUST", database = "BANKDB", length = 30)
record Customer(@Key @Field(name = "CNO", offset = 0, length = 6) String number,
                @Indexed(index = "BANKXN", field = "XNAME") @Field(name = "NAME", offset = 6, length = 12) String name,
                @Field(name = "CITY", offset = 18, length = 12) String city,
                @Child List<Account> accounts) {}

@Segment(name = "ACCT", length = 16)
record Account(@Key @Field(name = "ANO", offset = 0, length = 4) String number,
               @Field(name = "BAL", offset = 4, length = 6, type = FieldType.PACKED, scale = 2) BigDecimal balance,
               @Child List<Txn> transactions) {}

interface Customers extends OliviaDbRepository<Customer, String> {
    List<Customer> findByNumberStartingWith(String prefix);         // key range: qualified SSA
    List<Customer> findByName(String name);                          // secondary index: PROCSEQ
    Slice<Customer> findByNumberGreaterThanEqual(String n, Pageable p);
    List<NameOnly> findNamesByNumberStartingWith(String prefix);     // projection: SENFLD
    @Scan List<Customer> findByCity(String city);                    // every root: must be asked for
    List<Customer> findByNumberGreaterThan(String n, @AsOf long version);
}

@SpringBootApplication
@EnableOliviaDbRepositories
class App {}
```

```yaml
oliviadb:
  data-dir: /var/lib/oliviadb/bank
  library: classpath:dli/        # the DBDs (PSBs are generated from the mapping)
  data:
    psb-prefix: OLVSD            # generated PSBs OLVSDA (read-write) and OLVSDG (read-only)
```

What to know:

* The Java class is the record layout, as a copybook is: offsets, lengths and encodings
  are in the annotations; `SegmentLayout` is its canonical form with a content hash.
* `@Child` lists are read lazily from the same database record, in the unit of work that
  read the parent: iterate them inside the transaction (or the open `Stream`). Nested loops
  cost one DL/I call per segment and one per list end.
* `save` writes only what changed (REPL, ISRT, DLET); lists never read are not touched.
* A derived query must qualify on the key or an `@Indexed` property, or carry `@Scan`;
  otherwise the application does not start, and the message names the method.
* Read-only transactions (and repository reads outside a transaction) run the PROCOPT=G
  program. `@AsOf` reads at an OliviaDB commit version in a read-only program of its own.
* Sorting is the database's sequence; `Window` keyset positions assume a key-sequenced
  database.
