# Migrating from Spring Data JPA

**English** | [한국어](migration.ko.md)

Check [chapter 1](#1-whats-supported) for the features your application relies on, work through
[chapter 2](#2-migration-steps) in order, and review [chapter 3](#3-behavioral-differences) for
places where semantics differ.

## 1. What's Supported

✅ works as-is · ⚠️ works with limits · ❌ not supported.

### 1.1 Repositories

| Feature | Support | Notes |
| --- | :---: | --- |
| `CrudRepository` methods | ✅ | `save`, `findById`, `findAll`, `delete*`, etc. |
| `findBy*` derived queries | ✅ | Also `read*`, `get*`, `query*`, `search*`, `stream*`, `Distinct`, `First[N]`/`Top[N]` |
| `countBy*`, `existsBy*`, `deleteBy*` | ✅ | `deleteBy*` / `removeBy*` can return `Unit`, `Int`, or `Long` |
| LIKE and comparison keywords | ✅ | `Containing`, `StartingWith`, `EndingWith`, `Between`, `In`, `IsEmpty`, ... |
| `@Query` (JPQL) | ✅ | Named (`:name`) and contiguous positional (`?1`) parameters |
| `@Query` scalar, aggregate, DTO results | ✅ | HQL `SELECT new ...` constructor expressions |
| `@Query` (native SQL) | ⚠️ | Read-only; `Page` results require an explicit `countQuery` and no dynamic `Sort` |
| `@Modifying` | ⚠️ | JPQL only; return `Int`, `Long`, or `Unit` |
| `Page`, `Slice`, `Sort` | ✅ | |
| Specification, Query by Example | ❌ | Rewrite as JPQL `@Query` |
| Interface projections, `Tuple` / array results | ❌ | Use constructor DTO projections |
| `@EntityGraph` | ❌ | Use `LEFT JOIN FETCH` or `TransactionalAwareSessionProvider.fetch()` |

### 1.2 Transactions

| Feature | Support | Notes |
| --- | :---: | --- |
| `@Transactional`, `readOnly`, `timeout` | ✅ | On PostgreSQL, `timeout` also sets `SET LOCAL statement_timeout` |
| `@Transactional(isolation = ...)` | ⚠️ | Supported on PostgreSQL and MySQL/MariaDB; other DBs throw `InvalidIsolationLevelException` |
| `Propagation.REQUIRED` | ✅ | Default |
| `Propagation.REQUIRES_NEW` | ⚠️ | Top-level works; nested use is unsupported because it can exhaust the connection pool |
| Programmatic transactions | ✅ | `ReactiveTransactionExecutor` (`transactional {}`, `readOnly {}`) |
| `@TransactionalEventListener` | ✅ | Publish through the reactive `TransactionalEventPublisher` bean |

### 1.3 JPA Behavior

| Feature | Support | Notes |
| --- | :---: | --- |
| Dirty checking, first-level cache | ✅ | |
| Optimistic locking (`@Version`) | ✅ | |
| Entity lifecycle callbacks | ✅ | `@PrePersist`, `@PreUpdate`, `@PreRemove`, etc. |
| Auditing | ✅ | `@CreatedDate`, `@LastModifiedDate`, `@CreatedBy`, `@LastModifiedBy` |
| Lazy loading | ⚠️ | Not synchronous; use `FETCH JOIN` or `fetch()` |
| Pessimistic locking | ✅ | `@Lock(LockModeType.PESSIMISTIC_WRITE)` / `PESSIMISTIC_READ` on `find...` and HQL `@Query` |

### 1.4 Startup Validation

Unsupported features and invalid repository declarations are rejected **at startup**, not on first
invocation. Booting the application once after migrating surfaces most remaining issues immediately.

| Rejected declaration | Fix |
| --- | --- |
| Non-`suspend` query method (including `Flow` returns) | Declare `suspend fun ...: List<T>` |
| Overloads sharing the same name and arity | Rename one overload |
| `Top`/`First` combined with `Pageable` | Keep only one |
| Native `@Query` with `Sort` or a sorted `Pageable` | Move `ORDER BY` into the SQL |
| Native `@Modifying` | Rewrite as JPQL |
| `IgnoreCase` on a non-`String` property | Remove `IgnoreCase` |
| Unsupported derived keywords (`Near`, `Within`, `Regex`, `Exists`) | Rewrite with `@Query` |
| `Page`-returning `@Query` whose COUNT cannot be derived | Supply an explicit `countQuery` |

## 2. Migration Steps

### 2.1 Dependencies

On **Spring Boot 3.5**, remove `spring-boot-starter-data-jpa`. Spring Framework 6 cannot run
Hibernate ORM 7, so the two starters cannot share an application context. On **Spring Boot 4.0**,
they can coexist if needed.

```kotlin
val hrcVersion = "2.1.0"

dependencies {
    // Remove on Spring Boot 3.5:
    // implementation("org.springframework.boot:spring-boot-starter-data-jpa")

    // Add:
    implementation("io.clroot:hibernate-reactive-coroutines-spring-boot-starter:$hrcVersion")
    // Or for Spring Boot 4.0:
    // implementation("io.clroot:hibernate-reactive-coroutines-spring-boot-starter-boot4:$hrcVersion")

    runtimeOnly("io.vertx:vertx-pg-client:5.1.10") // or vertx-mysql-client
}
```

Keep your existing `spring.datasource` and `spring.jpa` configuration properties.

### 2.2 Repository Interfaces

Switch the base interface to Spring Data's `CoroutineCrudRepository`, mark every query method
`suspend`, and update query annotation imports to `io.clroot.hibernate.reactive.repository.query.*`.

```kotlin
// Before
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query

interface UserRepository : JpaRepository<User, Long> {
    fun findByEmail(email: String): User?

    @Query("SELECT u FROM User u WHERE u.status = :status")
    fun findByStatus(status: Status): List<User>
}

// After
import io.clroot.hibernate.reactive.repository.query.Query
import org.springframework.data.repository.kotlin.CoroutineCrudRepository

interface UserRepository : CoroutineCrudRepository<User, Long> {
    suspend fun findByEmail(email: String): User?

    @Query("SELECT u FROM User u WHERE u.status = :status")
    suspend fun findByStatus(status: Status): List<User>
}
```

`flush()`, `saveAndFlush()`, and `getReferenceById()` are removed. Flushing runs automatically on
transaction commit, and reference proxies become `findById()` calls.

### 2.3 Service and Controller Layers

Add `suspend` to callers up through the controller. `findById()` returns a nullable `T?` instead of
`Optional<T>`, so `orElseThrow` becomes `?:`.

```kotlin
// Before
@Transactional
fun rename(id: Long, name: String): User {
    val user = userRepository.findById(id).orElseThrow { NotFoundException() }
    user.name = name
    return user
}

// After
@Transactional
suspend fun rename(id: Long, name: String): User {
    val user = userRepository.findById(id) ?: throw NotFoundException()
    user.name = name
    return user
}
```

If using `@CreatedDate` / `@LastModifiedDate`, add `@EntityListeners(AuditingEntityListener::class)`
to entities; if using `@CreatedBy` / `@LastModifiedBy`, provide a `ReactiveAuditorAware` bean
reading `ReactiveSecurityContextHolder` (rather than the ThreadLocal `SecurityContextHolder`).

### 2.4 Lazy Loading

Replace implicit lazy property access with explicit loading. Accessing an uninitialized association
throws `HR000056` (collection) or `HR000037` (entity).

```kotlin
// Before
val parent = parentRepository.findById(id).orElseThrow()
parent.children.size

// After (recommended): FETCH JOIN
@Query("SELECT p FROM Parent p LEFT JOIN FETCH p.children WHERE p.id = :id")
suspend fun findByIdWithChildren(id: Long): Parent?

// After (alternative inside @Transactional): fetch()
val parent = parentRepository.findById(id) ?: throw NotFoundException()
sessionProvider.fetch(parent, Parent::children)
```

See [Usage Guide, chapter 5](usage-guide.md#5-loading-associations).

### 2.5 Replacing Unsupported Features

**`@EntityGraph` → FETCH JOIN**

```kotlin
// Before
@EntityGraph(attributePaths = ["children", "address"])
fun findById(id: Long): Parent?

// After
@Query("""
    SELECT p FROM Parent p
    LEFT JOIN FETCH p.children
    LEFT JOIN FETCH p.address
    WHERE p.id = :id
""")
suspend fun findByIdWithDetails(id: Long): Parent?
```

**Nested `REQUIRES_NEW` → transaction events.** Move independent post-commit side effects into a
`@TransactionalEventListener` fed by `TransactionalEventPublisher`.

```kotlin
// Before
@Transactional(propagation = Propagation.REQUIRES_NEW)
fun audit(event: AuditEvent) { ... }

// After
@Transactional
suspend fun placeOrder(command: PlaceOrderCommand) {
    orders.save(Order.create(command))
    events.publishEvent(OrderPlaced(command.orderId)).awaitSingleOrNull()
}

@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
fun audit(event: OrderPlaced) { ... }
```

See [Usage Guide, section 4.5](usage-guide.md#45-transaction-events-spring-boot-only) for event
publishing rules.

**Native `@Modifying` → JPQL**

```kotlin
// Before
@Modifying
@Query(value = "UPDATE users SET status = ?1", nativeQuery = true)
fun updateStatus(status: String): Int

// After
@Modifying
@Query("UPDATE User u SET u.status = :status")
suspend fun updateStatus(status: Status): Int
```

**Specification / Query by Example → `@Query` with nullable parameters**

```kotlin
@Query("""
    SELECT u FROM User u
    WHERE (:status IS NULL OR u.status = :status)
      AND (:name IS NULL OR u.name LIKE CONCAT('%', :name, '%'))
""")
suspend fun search(status: Status?, name: String?, pageable: Pageable): Page<User>
```

### 2.6 Tests

Run coroutine tests inside `runTest` or `runBlocking`, and add `hibernate-reactive-coroutines-blockhound`
([Usage Guide, chapter 6](usage-guide.md#6-detecting-blocking-calls)) to verify that no blocking
calls remain inside transaction blocks.

## 3. Behavioral Differences

| Area | Spring Data JPA | This library |
| --- | --- | --- |
| `findAll()` return type | `List<T>` | `Flow<T>` (cold, non-streaming: loads full result before emitting) |
| Wildcards in `Containing` etc. | Escapes `%` and `_` | Escapes `%`, `_`, and `\`; `Like` passes patterns untouched |
| `IgnoreCase` | Dialect-dependent | `LOWER()` on both sides; `String` properties only |
| `@Query` + `Sort` | Appended after `ORDER BY` | Same for JPQL; rejected at startup on native queries |
| Programmatic tx in `@Transactional` | Joins outer tx | Joins outer tx; write inside `readOnly = true` throws `ReadOnlyTransactionException` |
| Blocking calls in a transaction | Allowed | Forbidden; stalls the Vert.x event loop |

Delete semantics (load then remove), `save()` return behavior (new entities persisted in place;
existing entities merged), and `@Modifying(clearAutomatically = true)` match Spring Data JPA.

## 4. Checklist

- [ ] Removed `spring-boot-starter-data-jpa` (on Boot 3.5); added the starter and Vert.x SQL client
- [ ] Repositories extend `CoroutineCrudRepository` and declare `suspend` methods
- [ ] Updated `@Query`, `@Param`, `@Modifying` imports to `io.clroot.hibernate.reactive.repository.query.*`
- [ ] Services and controllers updated to `suspend`; `Optional` replaced with nullable handling
- [ ] Implicit lazy loading replaced with `FETCH JOIN` or `fetch()`
- [ ] `@EntityGraph`, nested `REQUIRES_NEW`, native `@Modifying`, and Specifications replaced
- [ ] Auditing listeners / `ReactiveAuditorAware` updated for reactive context
- [ ] Coroutine tests wrapped in `runTest` with BlockHound verification enabled
- [ ] Application boots cleanly with zero startup validation failures
