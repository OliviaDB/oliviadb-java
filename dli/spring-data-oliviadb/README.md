<!-- SPDX-License-Identifier: Apache-2.0 -->
# Spring Data OliviaDB

Add `com.olivia-db:spring-data-oliviadb:0.7.0` with the Spring Boot 4.2
starter to use Spring Data interfaces (Spring Boot 3.5: `spring-data-oliviadb-boot3` with
`oliviadb-spring-boot3-starter`, see [Spring Boot versions](../../docs/spring-boot-versions.md)). Choose the integration for your data:

- **Typed network aggregates:** extend
  `com.oliviadb.data.aggregate.AggregateRepository<M, ID>`, configure an
  `AggregateMapping` with generated paths, and enable
  `@EnableAggregateRepositories`. See the [typed aggregate guide](../../docs/spring-aggregates.md#spring-data-repositories)
  for a runnable repository pattern, CRUD, cursor paging and supported
  derived queries.
- **DL/I segments:** extend `OliviaDbRepository<T, ID>` with
  `@EnableOliviaDbRepositories`. Add `com.olivia-db:oliviadb-dli-mapping` too, which this module does not bring. See
  the [DL/I Spring Data guide](../../docs/spring-data.md).

> **Ask your agent:** Wire a repository for our generated root and profile.
> Verify one indexed query, one cursor continuation and a failed bulk write
> against the contract test before using it in a service.
