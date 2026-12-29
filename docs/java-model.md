<!-- SPDX-License-Identifier: Apache-2.0 -->
# Java: your classes as the model

`com.oliviadb.client.model` (artifact `oliviadb-client`) reads and writes the application's own classes. The
application writes no DTOs, paths or field names as text, and builds no requests. The generated `Db` of `oliviadb
codegen` stays as it is; the model does not replace it.

It needs a server with the capabilities `txn.returning`, `read.fetch` and `txn.idempotency-lookup` (0.7 or later).

## Classes

A node type is a record or a class with a no-argument constructor. The marks are those of
`com.oliviadb.client.schema`:

```java
@Aggregate(notFound = NoCustomer.class)
@Index(name = "customer_by_email", fields = "email", unique = true, raises = EmailTaken.class)
@Condition(name = "funds", value = "after balance >= 0", raises = InsufficientFunds.class)
public class Customer {
    @Key(type = "string(32)") String id;
    @Field(number = 1, type = "string(80)") String name;
    @Field(number = 2, type = "string(120)") String email;
    @Field(number = 3, type = "decimal(12,2)") BigDecimal balance;
    @Field(number = 4) Optional<Ref<Customer>> referrer;
    @ChildCollection Children<Order> orders;   // not a field of the schema
    @EntityVersion Version version;            // the version the node was read at
    Customer() {}
}

@Child(parent = Customer.class, unique = true)
public record Order(
        @Key(type = "string(36)") String number,
        @Field(number = 1, type = "string(80)") String item,
        @Field(number = 2, type = "decimal(12,2)") BigDecimal total) {}
```

* A node is read and written by its keys, so a keyed child is declared `@Child(.., unique = true)`: without it the
  emitted schema keeps twins, and the server asks which one.
* A field declared required that an answer lacks is a `DecodeException`; an optional one is `Optional.empty()` or
  null.
* A record with one component that is not a node is a **value type**, stored as its component
  (`record Money(BigDecimal amount)`). Its constructor runs when it is read.
* An `enum` is stored by its constants' names; `@Code("A")` gives a constant its stored code.
* `Ref<T>` is a stored reference: `Ref.of(address)` or `Ref.of(entity)`. It loads nothing; `get(ref)` reads it.
* `@Projection(Customer.class)` on a class that declares some of the fields reads just those, and is read only.
* A record with a `Children` component is built by the application with `null` there.
* In a module, open the classes' package to `com.oliviadb.client`.

`SchemaEmitter.emit(name, version, classes...)` writes the schema these classes describe. `@Size(max = n)` of
Bean Validation gives `string(n chars)` and `@Digits` gives `decimal`.

### The typed constants

The annotation processor in the client's jar writes `Customer_` beside each class: `Customer_.BALANCE`,
`Customer_.ORDERS`, the declared condition `Customer_.FUNDS`. A nested class `Shop.Order` gives `Shop_Order_`. A
wrong type or an unknown field does not compile.

Up to JDK 22 `javac` finds the processor on the class path. **From JDK 23 it must be named**:

```xml
<plugin>
  <groupId>org.apache.maven.plugins</groupId>
  <artifactId>maven-compiler-plugin</artifactId>
  <configuration>
    <annotationProcessorPaths>
      <path>
        <groupId>com.olivia-db</groupId>
        <artifactId>oliviadb-client</artifactId>
        <version>${oliviadb.version}</version>
      </path>
    </annotationProcessorPaths>
  </configuration>
</plugin>
```

## Open

```java
EntityDb db = EntityDb.open(client, "shop", 1, Customer.class, Order.class);
```

`client` is an `OliviaDbClient` (or any `JsonTransport`), or a `NativeTransport` such as a `NativePool`.

* Over HTTP, `open` checks the server's capabilities, the schema's name and version, and that each class's fields
  are in the deployed layouts with types they hold.
* Over the native protocol there is no catalog: a class is compared with a node's layout when the first node of the
  class is decoded, before any object is built from it. A write relies on the server's refusal of a field it does
  not have or a value of the wrong type; nothing of such a write is applied. A server that lacks a capability
  refuses the request that needs it.

Calls block. Where many wait, run them on virtual threads; there is no asynchronous form.

### What the key may read and write

`EntityDb.open` compares each class with what the server's data catalog says of the key's profile
(a server with the capability `catalog.fields`, 0.7.1):

* A field that the profile neither reads nor writes, or a masked field whose type is not a string,
  is a `SchemaException` that names it. A field the profile does not show is never read as `null`
  or as an empty `Optional`: a read whose answer does not give it is a `DecodeException`.
* A key that may only read part of a node uses a projection (`@Projection(Account.class)`), a record
  with the fields it reads. A class whose projection is given to `open` too is checked when it is
  first used, so the projection opens.
* Where row rules apply, `NotFoundException` says that the node may be hidden.
* Idempotency keys are made only where the profile declares `idempotency keep`.

Against an older server, or with a key without the read scope, the fields are not checked and `open`
says so in one warning of the logger `com.oliviadb.client.model`. Over the native protocol the
catalog itself is `client.catalog()` (capability `catalog.native`).

## Read

```java
Repository<Customer> customers = db.repository(Customer.class);
Address<Customer> ann = db.ref(Customer.class, "C1");
Address<Order> order = ann.child(Order.class, "o-1");

Optional<Customer> maybe = customers.find(ann);
Customer c = customers.get(ann, Customer_.ORDERS);   // with its orders, at one version
List<Customer> several = customers.getAll(List.of(ann, db.ref(Customer.class, "C2")));
Optional<Customer> byMail = customers.findBy(Customer_.EMAIL, "ann@example.com");
```

A repository of the application extends `Repository<T>`:

```java
final class Customers extends Repository<Customer> {
    Customers(EntityDb db) {
        super(db, Customer.class);
    }
}
```

Iterating a collection that was not fetched throws `NotLoadedException`. A collection the server cut goes on with
pages. `getAll` of more than 100 addresses is several requests, each at its own version.

### Listings

`list()`, `list(parent)` and `listBy` give a `Listing`, read page by page as it is iterated:

```java
var orders = db.repository(Order.class).list(ann);
for (Order o : orders.where(Order_.ITEM.eq("pen"))) { ... }
Page<Order> newest = orders.descending().limit(20).page();
Page<Order> next = orders.descending().limit(20).after(newest.cursor()).page();
```

`from` and `to` take a key or its leading parts, inclusive. `listBy` takes values for all the index's parts, or for
all but the last (then `from` and `to` bound the last); it has no `descending`. All pages are of one version where
the profile says `as_of allowed`; otherwise they read the data as they are, `page().oneState()` is false, and
`snapshot(Snapshot.REQUIRED)` refuses that instead.

## Cases of a `variant on` as subclasses

A type with a `discriminator` is a sealed class or interface, and each permitted subclass is a case.
The application writes no discriminator field.

```java
@Aggregate(discriminator = "kind")
public abstract sealed class Party permits Person, Organisation, OtherParty {
    @Key(type = "string(32)") String id;
    @Field(type = "string(80)") String name;
}

@Case(name = "person", code = "P")
public final class Person extends Party {
    @Field LocalDate born;
}

@Case(name = "company", code = "C")
@Case(name = "trust", code = "T")
public final class Organisation extends Party {
    @Discriminator String kind;               // which of the two: a String or an enum
    @Field(type = "string(20)") String reg_no;
}

@UnknownCase
public final class OtherParty extends Party {  // a member a newer schema added
    @Discriminator String kind;
}
```

Give `open` (and `SchemaEmitter.emit`) the sealed type only: its `permits` clause names the cases,
and its order is the order of the enum's members and of the blocks of `variant on`. A sealed
*interface* with records as cases works too: what the interface declares as methods (`String id();`)
is common to the cases, which mark those components alike. Indexes, conditions and profiles go on
the sealed type, whose metamodel (`Party_`) names the common fields; `Person_` names all of the
case's. `discriminatorNumber` is the field number for schemas that state numbers.

A repository of `Party` gives every node as its case's class. A repository of `Person` gives people
only: its listings add the condition, and `get` or `find` of a company throws `OtherCaseException`.
In Spring these are two repository beans, `extends Repository<Party>` and `extends Repository<Person>`.
A case field is not optional. Without an `@UnknownCase`, reading a member that has no class is a
decode error naming the node; with it the node can be saved in its common fields and deleted. Declare
it in a service that is released separately from the schema.

A save never changes the case. `db.changeCase(party, new Person(...))` (also `tx.changeCase`) sends
one update guarded by what `party` was read at: the old case's fields and their index entries are
removed with it, `party` is stale and the new object is the node.

## Write

```java
db.insert(customer);
db.insertUnder(ann, new Order("o-1", "pen", new BigDecimal("4.00")));

Customer c = customers.get(ann);
c.name = "Ann B.";
db.save(c);                    // the changed fields, if nobody changed the node since it was read

db.update(before, after);      // the same for two records
db.saveByField(c);             // guards only the changed fields' loaded values
db.delete(c);                  // guarded; db.delete(address) is not
```

Nothing cascades: children are written by their own calls. Every write returns a `Receipt`: `address`, `version`,
`outcome`, `replayed`, and `value` when the server returned the whole node. A mutable object is refreshed from it;
for a record the receipt's `value` is the new object and the old one is stale.

What the SDK knows of an object is kept beside it. `save`, `update` and `delete` of an object that was not read or
inserted by this `EntityDb`, or whose values are no longer the server's, throw `StaleEntityException`.

`saveByField` is weaker than `save`: two writers of different fields both succeed, so no rule between two fields
holds, and a value changed and changed back is not seen.

## Transactions

```java
db.runTxn(tx -> {
    var customer = db.ref(Customer.class, id);
    tx.check(customer, Customer_.BALANCE.ge(order.total()));
    tx.increment(customer, Customer_.BALANCE, order.total().negate());
    tx.insertUnder(customer, order);
});
```

**Read first, then write**: a read after the first write of a run is `ReadAfterWriteException`. What a run read is
what its commit depends on:

| read | the commit depends on |
|---|---|
| `get`, `find`, `getAll` | the node as read; a node that was not there must still not be there |
| `get(.., FIELD)`, `list(type, parent)` | the node and everything under it |
| `peek`, `listUnguarded`, `findByUnguarded`, `listByUnguarded` | nothing |

When something depended on changed, `runTxn` runs the work again, at most three more times; `transaction` runs it
once. The work may run more than once: mail and payments that must happen once go after the commit. The objects of
a refused run are stale, and receipts are filled only at the commit.

A work that only reads is confirmed before its result is returned. With up to 100 single nodes this needs the read
scope; with a fetched subtree, a `check`, a `require` or more nodes it needs the write scope.

Write the body of a consumer in braces: `db.runTxn(tx -> tx.increment(..))` is ambiguous to `javac`, `db.runTxn(tx
-> { tx.increment(..); })` is not.

Writes that read nothing: `increment` (numeric fields only), `set`, `check(target, condition[, exception])` and
`require(target, condition)`. They go in the order called. A declared condition that starts with `after` is about the
result, so it is sent after all the writes of the request, wherever `require` was called; a condition without
`after`, and every `check`, stand where they were called.

`db.begin()` gives a transaction the caller ends with `commit()` or `rollback()`, one attempt; `db.joining(..)` and
`db.current()` are how a framework binds it to a thread. An application uses `runTxn`.

## Refusals as the application's exceptions

| refusal | declared on |
|---|---|
| a node that is not there | `notFound` of `@Aggregate` or `@Child` |
| an insert of a key that exists | `alreadyExists` |
| a unique index entry that is taken | `raises` of `@Index` |
| a declared condition that does not hold | `raises` of `@Condition` |
| an ad-hoc check | the third argument of `tx.check` |

Each exception class has a constructor from `Refusal` (kind, address, index, condition, cause). Where nothing is
declared the client's exception is raised (`NotFoundException`, `DuplicateKeyException`, ...). A guard that fails
is `ConcurrentUpdateException`.

## An answer that does not come

Where the profile says `idempotency keep <duration>` the SDK gives every write and every commit a key and, when the
outcome is unknown, sends the same request again, at most three times. Then `OutcomeUnknownException`, whose `key()`
answers to `db.txnResult(key)`. Without the line nothing is sent twice. Declare it:

```
profile shop for service "shop" {
  consistency strong
  idempotency keep 1d
  ...
}
```

To recover across a restart, give the transaction a key of the application:

```java
try {
    db.runTxn(TxnOptions.key("order-" + orderId), tx -> { ... });
} catch (AlreadyCommittedException done) {
    // The success path after a restart: the order was placed before. done.result() says what was written.
}
```

## Spring

With the starter (`oliviadb-spring-boot-starter`, or the Boot 3 one), `oliviadb.client.url` (or
`native-address`) and

```properties
oliviadb.model.schema=shop
oliviadb.model.version=1
# only when the classes are outside the application's packages
oliviadb.model.packages=com.example.shop.model
```

there is an `EntityDb` bean over the application's `@Aggregate`, `@Child` and `@Projection` classes and a
`modelTransactionManager`. Repositories are the application's beans:

```java
@Component
class Customers extends Repository<Customer> {
    Customers(EntityDb db) {
        super(db, Customer.class);
    }
}

@Service
class Shop {
    private final EntityDb db;

    Shop(EntityDb db) {
        this.db = db;
    }

    @Transactional
    public void place(String id, Order order) {
        Tx tx = db.current().orElseThrow();
        var customer = db.ref(Customer.class, id);
        tx.check(customer, Customer_.BALANCE.ge(order.total()), NoMoney.class);
        tx.increment(customer, Customer_.BALANCE, order.total().negate());
        tx.insertUnder(customer, order);
    }
}
```

In a `@Transactional` method the handle's writes are queued and sent at commit, and the repositories' reads are the
transaction's reads: the commit depends on them, and reading after a write is refused. It is one attempt: a node
that changed under the method is a `ConcurrentUpdateException`, and the method is not run again. A rollback sends
nothing. `findBy`, `listBy` and a `list()` of roots cannot be depended on, so there they are refused: use
`db.current().orElseThrow().findByUnguarded(..)`. An object read before the transaction began cannot be saved in
it: read it in the method.

Annotate a repository `@Component`, not `@Repository`: its methods are final, and a class proxy of it is refused at
start. Where the context also has the typed client's or the DL/I transaction manager, the model's is the default
one; `oliviadb.client.primary-transaction-manager=model|aggregate|dli` chooses.
