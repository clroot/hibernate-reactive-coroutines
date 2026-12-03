# Usage Guide

**English** | [한국어](usage-guide.ko.md)

Start with the setup chapter for your framework: [Spring Boot](#1-spring-boot-setup) or
[Ktor](#2-ktor-setup). Everything from [chapter 3](#3-repositories) onward applies to both
integrations, and framework-specific sections state so in their headings.

## Table of Contents

- [1. Spring Boot Setup](#1-spring-boot-setup)
- [2. Ktor Setup](#2-ktor-setup)
- [3. Repositories](#3-repositories)
- [4. Transactions](#4-transactions)
- [5. Loading Associations](#5-loading-associations)
- [6. Detecting Blocking Calls](#6-detecting-blocking-calls)
- [7. Observability (Spring Boot only)](#7-observability-spring-boot-only)

## 1. Spring Boot Setup

### 1.1 Basics & Managed Classes

Choose the starter matching your Spring Boot major version:

- **Spring Boot 3.5.x**: `io.clroot:hibernate-reactive-coroutines-spring-boot-starter`
- **Spring Boot 4.0.x**: `io.clroot:hibernate-reactive-coroutines-spring-boot-starter-boot4`

The starter reads standard `spring.datasource` and `spring.jpa` properties and translates the JDBC
URL into Vert.x form (`jdbc:` is stripped). Library-specific properties live under
`spring.jpa.properties.hibernate.reactive`.

```yaml
spring:
  datasource:
    url: jdbc:postgresql://localhost:5432/mydb
    username: user
    password: password
  jpa:
    database-platform: org.hibernate.dialect.PostgreSQLDialect
    hibernate:
      ddl-auto: validate
    show-sql: true
    properties:
      hibernate:
        format_sql: true
        reactive:
          pool-size: 10
          ssl-mode: verify-full
          trust-certificate: /run/secrets/postgres-ca.pem
```

- **Managed class scanning**: The starter scans the `@SpringBootApplication` packages for
  `@Entity`, `@Embeddable`, `@MappedSuperclass`, and `@Converter` (registering `AttributeConverter`
  implementations with `autoApply` support).
- **Schema migrations**: Database migration and initialization tools (Liquibase, Flyway, Spring SQL
  init) automatically run before Hibernate Reactive creates and validates the session factory
  (`ddl-auto: validate`).
- **Optional dialect**: `spring.jpa.database-platform` is optional when Hibernate can infer the
  dialect from connection metadata.
- **JPA property passthrough**: All properties under `spring.jpa.properties.*` (except
  `hibernate.reactive.*`) are forwarded to Hibernate `Configuration` and override calculated
  defaults. Common properties such as `hibernate.default_batch_fetch_size`,
  `hibernate.jdbc.batch_size`, `hibernate.physical_naming_strategy`, `hibernate.jdbc.time_zone`,
  and `hibernate.cache.*` are included in `spring-configuration-metadata.json` for IDE completion.

### 1.2 Connection Pool

| Property | Description | Default |
| --- | --- | --- |
| `pool-size` | Maximum connection pool size | `10` |
| `connect-timeout` | Maximum wait time for a connection (ms) | Vert.x default |
| `idle-timeout` | Maximum idle connection lifetime (ms) | Vert.x default |
| `max-wait-queue-size` | Maximum number of requests waiting for a connection | Vert.x default |

Set `connect-timeout` and `max-wait-queue-size` together in production. If both are unset, the wait
queue is unbounded: when the database slows down, requests pile up instead of failing fast and can
stall the application.

### 1.3 Vert.x Instance

The starter creates a `Vertx` instance and exposes it as a `Vertx` bean. If your application defines
its own `Vertx` bean, the starter reuses it so the whole application shares one Vert.x instance.

The settings below go under `spring.jpa.properties.hibernate.reactive.vertx` and apply only when the
starter creates the `Vertx` bean:

| Property | Description | Default |
| --- | --- | --- |
| `event-loop-pool-size` | Number of event-loop threads | 2 × CPU cores |
| `max-event-loop-execute-time` | Hold time before the blocked-thread checker warns | `2s` |
| `blocked-thread-check-interval` | Interval between blocked-thread checks | `1s` |
| `warning-exception-time` | Hold time after which warnings include a stack trace | `5s` |

Durations use Spring duration syntax (`500ms`, `2s`). Transaction blocks run on these event loops, so
lowering the threshold durations in production surfaces accidental blocking calls and their stack
traces immediately.

```yaml
spring:
  jpa:
    properties:
      hibernate:
        reactive:
          vertx:
            event-loop-pool-size: 4
            max-event-loop-execute-time: 500ms
            warning-exception-time: 2s
```

### 1.4 Sharing Event Loops

In a WebFlux application, reactor-netty and Vert.x run separate event-loop pools by default. Set
`share-event-loops: true` to run the embedded Netty web server on the Vert.x event loops so HTTP
handling and database I/O share one thread pool.

```yaml
spring:
  jpa:
    properties:
      hibernate:
        reactive:
          vertx:
            share-event-loops: true
```

Requests start directly on a Vert.x event-loop thread, eliminating the thread switch when entering
a transaction and extending the blocked-thread checker, built-in runtime blocking guards, and
BlockHound ([chapter 6](#6-detecting-blocking-calls)) to the web layer. The starter also marks
Vert.x event-loop threads with Reactor's `NonBlocking` interface via a `VertxThreadFactory` SPI, so
WebFlux's `Mono.block()` protection remains active when sharing loops. If your application defines
its own `ReactorResourceFactory` bean, that bean wins.

> [!WARNING]
> With separate pools, a blocking call inside a transaction stalls only the database layer. With
> shared event loops, the same mistake stalls every HTTP connection on that loop, including health
> checks. Verify blocking-call safety with BlockHound in tests and tighten the blocked-thread
> checker thresholds before enabling this in production.

### 1.5 SSL

| `ssl-mode` | Behavior |
| --- | --- |
| `disable` | No SSL (default). |
| `allow` | Use SSL only if the server requires it. |
| `prefer` | Try SSL first, fall back to plaintext. |
| `require` | SSL required; certificate verified against the JVM default trust store. |
| `verify-ca` | SSL required; certificate verified against the PEM CA in `trust-certificate`. |
| `verify-full` | `verify-ca` plus HTTPS hostname verification. |

`verify-ca` and `verify-full` require `trust-certificate` (path to a PEM CA certificate). Any TLS
configuration error aborts startup instead of downgrading to plaintext.

A non-`disable` `spring.jpa.properties.hibernate.reactive.ssl-mode` takes precedence over the JDBC
URL `sslmode` query parameter. On PostgreSQL URLs, `sslmode` and `currentSchema` are extracted into
Hibernate settings and stripped from the Vert.x URL; other query parameters pass through untouched.

### 1.6 Repository Scanning

The starter scans the `@SpringBootApplication` package for interfaces extending Spring Data's
`CoroutineCrudRepository` and registers them as beans automatically without requiring `@Repository`.

```kotlin
// Default: scan from the @SpringBootApplication package.
@SpringBootApplication
class MyApplication

// Scan specific packages instead.
@SpringBootApplication
@EnableHibernateReactiveRepositories(basePackages = ["com.example.repository"])
class MyApplication
```

## 2. Ktor Setup

Add `io.clroot:hibernate-reactive-coroutines-ktor` and the Vert.x SQL client for your database.
Ktor 3.5 is supported with zero runtime dependency on Spring.

```kotlin
dependencies {
    implementation("io.clroot:hibernate-reactive-coroutines-ktor:2.1.0")
    runtimeOnly("io.vertx:vertx-pg-client:5.1.10")
    // Required when connecting to PostgreSQL with SCRAM authentication:
    runtimeOnly("com.ongres.scram:scram-client:3.4")
}
```

### 2.1 Installing the Plugin

```kotlin
import io.clroot.hibernate.reactive.ktor.HibernateReactive
import io.clroot.hibernate.reactive.repository.CoroutineCrudRepository
import io.clroot.hibernate.reactive.repository.query.Query
import jakarta.data.Sort
import jakarta.data.page.Page
import jakarta.data.page.PageRequest

interface UserRepository : CoroutineCrudRepository<User, Long> {
    suspend fun findByActive(active: Boolean, pageRequest: PageRequest, sort: Sort<User>): Page<User>

    @Query("FROM User u WHERE u.email = :email")
    suspend fun findByEmail(email: String): User?
}

fun Application.module() {
    install(HibernateReactive) {
        database {
            url = "postgresql://localhost:5432/mydb"
            username = "user"
            password = "password"
            schemaGeneration = "validate"
            poolSize = 10
            showSql = false
            property("hibernate.format_sql", true)
        }
        repository<UserRepository, User, Long>()
    }
}
```

| `database {}` option | Description | Default |
| --- | --- | --- |
| `url` | Reactive (`postgresql://host:port/db`) or JDBC (`jdbc:...`) connection URL (`jdbc:` is stripped) | none |
| `username`, `password` | Database credentials | none |
| `schemaGeneration` | Value for `hibernate.hbm2ddl.auto` | `"none"` |
| `poolSize` | Maximum pool size (must be > 0) | `10` |
| `showSql` | Log executed SQL statements | `false` |
| `property(name, value)` | Arbitrary Hibernate setting | |

Registering a repository with `repository<R, T, ID>()` (or `repository(R::class, T::class, ID::class)`)
automatically registers `T` as a managed entity. For entities without a repository, register them
with `entity<T>()` or `entities(A::class, B::class)`. The plugin never scans the classpath.

Plugin resources are accessed via `Application` extension properties:

| Accessor | Returns |
| --- | --- |
| `hibernateRepository<R>()` | Registered repository proxy |
| `hibernateTransactionExecutor` | `ReactiveTransactionExecutor` |
| `hibernateSessionProvider` | `ReactiveSessionProvider` |
| `hibernateSessionFactory` | `Mutiny.SessionFactory` |
| `hibernateReactive` | `HibernateReactiveResources` bundle |

The plugin does not wrap HTTP requests in a transaction. A repository call outside a transaction
opens and closes its own session. Group multiple operations with `transactional {}` or
`readOnly {}` ([section 4.1](#41-reactivetransactionexecutor)).

### 2.2 Ktor DI

Add `io.ktor:ktor-server-di` and set `dependencyInjection = true` to publish registered
repositories, `ReactiveTransactionExecutor`, `ReactiveSessionProvider`, `Vertx`, and
`HibernateReactiveResources` to Ktor's DI container.

```kotlin
fun Application.module() {
    install(HibernateReactive) {
        database {
            url = environment.config.property("database.url").getString()
            username = environment.config.property("database.username").getString()
            password = environment.config.property("database.password").getString()
            schemaGeneration = "validate"
        }
        dependencyInjection = true
        repository<UserRepository, User, Long>()
    }

    val users: UserRepository by dependencies
    val tx: ReactiveTransactionExecutor by dependencies
    val userService = UserService(tx, users)

    routing {
        post("/users") {
            val request = call.receive<CreateUserRequest>()
            call.respond(HttpStatusCode.Created, userService.create(request))
        }
    }
}
```

`Mutiny.SessionFactory` is intentionally omitted from direct DI registration—reach it through
`HibernateReactiveResources.sessionFactory`. This prevents Ktor DI's `AutoCloseable` cleanup from
bypassing the external resource ownership flags below.

### 2.3 External Resources and Ownership

If your application already manages a `Vertx` instance or `Mutiny.SessionFactory`, pass them directly
instead of `database {}`:

```kotlin
install(HibernateReactive) {
    vertx = applicationVertx
    sessionFactory = applicationSessionFactory
    closeExternalVertx = false          // default
    closeExternalSessionFactory = false // default

    repository<UserRepository, User, Long>()
}
```

- Resources created by the plugin are closed on `ApplicationStopping` (session factory first, then
  Vert.x).
- Externally supplied resources are left open unless `closeExternalSessionFactory = true` or
  `closeExternalVertx = true`.
- Passing only `sessionFactory` is enough when it exposes Vert.x through Hibernate Reactive's
  `Implementor` SPI. If both `vertx` and `sessionFactory` are set, they must refer to the same
  instance or startup fails.
- Custom session factories that do not expose Vert.x via the `Implementor` SPI require `vertx` to be
  configured explicitly.

## 3. Repositories

### 3.1 Spring Boot vs. Ktor

| Aspect | Spring Boot | Ktor |
| --- | --- | --- |
| Base interface | `org.springframework.data.repository.kotlin.CoroutineCrudRepository` | `io.clroot.hibernate.reactive.repository.CoroutineCrudRepository` |
| Query annotations | `io.clroot.hibernate.reactive.repository.query.{Query, Param, Modifying}` | same |
| Paging and sorting types | Spring Data `Pageable`, `Page`, `Slice`, `Sort` | Jakarta Data `PageRequest`, `Page`, `Sort`, `Order` |
| Registration | Classpath scan | `repository<R, T, ID>()` |
| New-entity detection | `Persistable` first, then shared rule | Shared rule (`@Version`, then ID) |
| Created/modified timestamps | `@CreatedDate`, `@LastModifiedDate` + `AuditingEntityListener` | Hibernate `@CreationTimestamp`, `@UpdateTimestamp` |
| Created/modified users | `ReactiveAuditorAware` + Spring Data annotations | `ReactiveAuditorAware` + library `@CreatedBy`, `@LastModifiedBy` |

The Ktor base interface extends Jakarta Data's `DataRepository` as a coroutine contract. It is not a
full Jakarta Data provider: lifecycle annotations, `@Find`, `Limit`, `CursoredPage`, and synchronous
repository interfaces are unsupported.

### 3.2 Built-in CRUD

| Method | Returns | Notes |
| --- | --- | --- |
| `save(entity)` | `T` | Persists new entities in place; merges existing ones |
| `saveAll(entities)` | `Flow<T>` | Accepts `Iterable<T>` or `Flow<T>` (Spring) |
| `findById(id)` | `T?` | Returns `null` when absent |
| `findAll()` | `Flow<T>` | Ktor also provides `PageRequest`/`Sort`/`Order` overloads returning `Page<T>` or `List<T>` |
| `findAllById(ids)` | `Flow<T>` | Accepts `Iterable<ID>` or `Flow<ID>` |
| `count()` | `Long` | |
| `existsById(id)` | `Boolean` | |
| `deleteById(id)`, `delete(entity)`, `deleteAllById(ids)`, `deleteAll()`, `deleteAll(entities)` | `Unit` | |

- **New-entity detection**: An entity is treated as new when its `@Version` field is `null`, or—when
  there is no `@Version`—when its `@Id` is `null` or a primitive zero default. Assigned IDs without
  `@Version` therefore merge unless the entity implements Spring's `Persistable` on Spring Boot.
- **`save` behavior**: New entities are persisted in place (generated IDs are assigned on the passed
  instance). Existing entities are merged, so always keep using the returned instance.
- **Deletes load then remove**: Entity cascades and `@PreRemove` callbacks execute, at the cost of
  an extra `SELECT`. For bulk deletes, write `@Modifying @Query("DELETE ...")`.
- **`Flow` is not streaming**: Full query results are loaded into memory before emitting. Paginate
  large tables.
- **`@JvmInline` value classes** are supported as entity ID types.

### 3.3 Derived Queries

Method names are parsed into HQL at startup and validated against the JPA entity properties.

```kotlin
interface UserRepository : CoroutineCrudRepository<User, Long> {
    suspend fun findByEmail(email: String): User?
    suspend fun findByNameAndStatus(name: String, status: Status): User?
    suspend fun findAllByStatus(status: Status): List<User>
    suspend fun findAllByNameContaining(name: String): List<User>
    suspend fun findTop5ByStatusOrderByCreatedAtDesc(status: Status): List<User>
    suspend fun existsByEmail(email: String): Boolean
    suspend fun countByStatus(status: Status): Long
    suspend fun deleteByEmail(email: String): Int   // Unit, Int, or Long
}
```

Supported subject prefixes: `find`, `read`, `get`, `query`, `search`, `stream`, `count`, `exists`,
`delete`, `remove`, plus `Distinct`, `First[N]`, `Top[N]`, and `AllIgnoreCase`.

| Keyword | Example | Condition |
| --- | --- | --- |
| `And` / `Or` | `findByNameAndEmail`, `findByNameOrEmail` | `name = ? AND email = ?` / `OR` |
| `Is` / `Equals` / `Not` / `IsNot` | `findByStatusNot` | `status <> ?` |
| `Between` | `findByAgeBetween` | `age BETWEEN ? AND ?` |
| `LessThan` / `LessThanEqual` / `GreaterThan` / `GreaterThanEqual` | `findByAgeLessThan` | `<` / `<=` / `>` / `>=` |
| `Before` / `After` | `findByCreatedAtBefore` | `<` / `>` |
| `Like` / `NotLike` | `findByNameLike` | `name LIKE ?` (pattern passed as-is) |
| `Containing` / `NotContaining` | `findByNameContaining` | `name LIKE %?%` (escapes `%`, `_`, `\`) |
| `StartingWith` / `EndingWith` | `findByNameStartingWith` | `name LIKE ?%` / `%?` (escapes `%`, `_`, `\`) |
| `In` / `NotIn` | `findByStatusIn` | `status IN (?)` / `NOT IN` |
| `IsNull` / `IsNotNull` | `findByDeletedAtIsNull` | `deletedAt IS NULL` / `IS NOT NULL` |
| `IsEmpty` / `IsNotEmpty` | `findByRolesIsEmpty` | `roles IS EMPTY` / `IS NOT EMPTY` |
| `True` / `False` | `findByActiveTrue` | `active = TRUE` / `FALSE` |
| `IgnoreCase` / `AllIgnoreCase` | `findByEmailIgnoreCase` | `LOWER(email) = LOWER(?)` (`String` only) |
| `OrderBy` (`Asc` / `Desc`) | `findByStatusOrderByNameAsc` | `ORDER BY name ASC` |

- Nested properties (such as `findByAddressCity` or `findByAddress_City`) are resolved against the
  entity hierarchy.
- Entity names are read from the JPA metamodel, so `@Entity(name = "...")` works as expected.
- Invalid property paths, unsupported keywords (`Near`, `Within`, `Regex`, `Exists`), `IgnoreCase`
  on non-`String` properties, overloads sharing the same name and arity, and non-`suspend` query
  methods fail startup immediately.

### 3.4 @Query

Both Spring Boot and Ktor use this library's query annotations:

```kotlin
import io.clroot.hibernate.reactive.repository.query.Modifying
import io.clroot.hibernate.reactive.repository.query.Param
import io.clroot.hibernate.reactive.repository.query.Query
```

```kotlin
interface UserRepository : CoroutineCrudRepository<User, Long> {
    // Named parameters match Kotlin parameter names automatically (requires -java-parameters).
    @Query("SELECT u FROM User u WHERE u.status = :status AND u.role = :role")
    suspend fun findByStatusAndRole(status: Status, role: Role): List<User>

    // Use @Param to bind under a different parameter name.
    @Query("FROM User u WHERE u.status = :s")
    suspend fun findByStatus(@Param("s") status: Status): List<User>

    // Positional parameters start at ?1 and must be contiguous.
    @Query("SELECT u FROM User u WHERE u.age BETWEEN ?1 AND ?2")
    suspend fun findByAgeBetween(minAge: Int, maxAge: Int): List<User>

    // Native SQL is read-only.
    @Query("SELECT * FROM users WHERE status = :status", nativeQuery = true)
    suspend fun findNative(status: String): List<User>
}
```

- Named (`:name`) and positional (`?1`) parameters cannot be mixed in the same query, and unlabeled
  `?` placeholders are rejected.
- PostgreSQL dollar-quoted literals (`$$...$$`) and SQL comments (`--`, nested `/* ... */`) are
  rejected because Hibernate's HQL and native parsers handle them differently.
- A `Sort` (or a `Pageable`/`PageRequest` carrying one) is appended to JPQL queries after existing
  `ORDER BY` clauses. Native queries do not accept dynamic sort parameters.

#### Projections

Scalars, aggregates, and HQL constructor expressions (`SELECT new ...`) are supported. Interface
projections, `Tuple`, and raw array results are not supported.

```kotlin
data class UserSummary(val name: String, val age: Int)

@Query("SELECT COUNT(u) FROM User u WHERE u.status = :status")
suspend fun countByStatus(status: Status): Long

@Query("SELECT u.name FROM User u ORDER BY u.name")
suspend fun findNames(): List<String>

@Query("SELECT new com.example.UserSummary(u.name, u.age) FROM User u ORDER BY u.name")
suspend fun findSummaries(): List<UserSummary>
```

### 3.5 @Modifying

Annotate JPQL `UPDATE` and `DELETE` statements with `@Modifying`. Allowed return types are `Int`,
`Long`, or `Unit`. Native SQL (`nativeQuery = true`) is not supported with `@Modifying`.

```kotlin
@Modifying
@Query("UPDATE User u SET u.status = :newStatus WHERE u.status = :oldStatus")
suspend fun updateStatus(oldStatus: Status, newStatus: Status): Int
```

Bulk updates do not refresh entities already loaded in the current session. Use
`@Modifying(clearAutomatically = true)` if subsequent reads in the same transaction must see the
updated values from the database.

### 3.6 Pagination and Sorting

```kotlin
// Spring Boot
interface UserRepository : CoroutineCrudRepository<User, Long> {
    suspend fun findAllByStatus(status: Status, pageable: Pageable): Page<User>
    suspend fun findAllByStatus(status: Status, pageable: Pageable): Slice<User>
}

val page = users.findAllByStatus(
    Status.ACTIVE,
    PageRequest.of(0, 10, Sort.by("createdAt").descending()),
)
```

```kotlin
// Ktor
interface UserRepository : CoroutineCrudRepository<User, Long> {
    suspend fun findAllByStatus(status: Status, pageRequest: PageRequest, order: Order<User>): Page<User>
    suspend fun findByNameContaining(name: String, sort: Sort<User>): List<User>
}

val page = users.findAllByStatus(
    Status.ACTIVE,
    PageRequest.ofPage(1, 10, true),
    Order.by(Sort.desc("createdAt")),
)
```

| Return Type | `COUNT` query behavior |
| --- | --- |
| Spring `Page<T>` | Executes a count query |
| Spring `Slice<T>` | Skips count query (`pageSize + 1` fetch) |
| Jakarta Data `Page<T>` | Skips count query when `PageRequest.withoutTotal()` is passed (calling `totalElements()` throws) |

Jakarta Data support is offset-based only; `CursoredPage` is not implemented. `Top`/`First` cannot
be combined with `Pageable`/`PageRequest`.

#### Automatic COUNT Queries

A `@Query` returning `Page` automatically derives a `COUNT` query only for simple entity queries
(such as `SELECT u FROM User u ...` or `FROM User u ...`). Supply an explicit `countQuery` when the
query uses any of:

- Non-entity projections, joins (including `JOIN FETCH` and implicit path joins), `GROUP BY`,
  `HAVING`, set operations (`UNION`/`INTERSECT`/`EXCEPT`), or a trailing `SELECT`
- Query-level pagination (`LIMIT`/`OFFSET`/`FETCH`), or parameterized `ORDER BY`
- Sort expressions with functions or multi-segment path navigation
- `nativeQuery = true`

```kotlin
@Query(
    value = "SELECT u FROM User u LEFT JOIN FETCH u.roles WHERE u.status = :status",
    countQuery = "SELECT COUNT(u) FROM User u WHERE u.status = :status",
)
suspend fun findWithRoles(status: Status, pageable: Pageable): Page<User>
```

### 3.7 Auditing

#### Spring Boot

`@CreatedDate` and `@LastModifiedDate` are populated by `AuditingEntityListener`.

```kotlin
import io.clroot.hibernate.reactive.spring.boot.auditing.AuditingEntityListener
import org.springframework.data.annotation.CreatedBy
import org.springframework.data.annotation.CreatedDate
import org.springframework.data.annotation.LastModifiedBy
import org.springframework.data.annotation.LastModifiedDate

@Entity
@EntityListeners(AuditingEntityListener::class)
class User(
    @Id @GeneratedValue val id: Long? = null,
    var name: String,
    @CreatedDate var createdAt: Instant? = null,
    @LastModifiedDate var updatedAt: Instant? = null,
    @CreatedBy var createdBy: String? = null,
    @LastModifiedBy var updatedBy: String? = null,
)
```

`@CreatedBy` and `@LastModifiedBy` require a single `ReactiveAuditorAware` bean. In WebFlux, the
ThreadLocal `SecurityContextHolder` is empty, so read from `ReactiveSecurityContextHolder`:

```kotlin
import io.clroot.hibernate.reactive.repository.auditing.ReactiveAuditorAware
import kotlinx.coroutines.reactor.awaitSingleOrNull
import org.springframework.security.core.context.ReactiveSecurityContextHolder
import org.springframework.stereotype.Component

@Component
class SecurityAuditorAware : ReactiveAuditorAware<String> {
    override suspend fun getCurrentAuditor(): String? =
        ReactiveSecurityContextHolder.getContext()
            .awaitSingleOrNull()
            ?.authentication
            ?.name
}
```

#### Ktor

On Ktor, use Hibernate's `@CreationTimestamp` and `@UpdateTimestamp` for timestamps (no listener or
plugin configuration required), and this library's `@CreatedBy` and `@LastModifiedBy` for users:

```kotlin
import io.clroot.hibernate.reactive.repository.auditing.CreatedBy
import io.clroot.hibernate.reactive.repository.auditing.LastModifiedBy
import org.hibernate.annotations.CreationTimestamp
import org.hibernate.annotations.UpdateTimestamp

@Entity
class User(
    @Id @GeneratedValue val id: Long? = null,
    var name: String,
    @CreationTimestamp var createdAt: Instant? = null,
    @UpdateTimestamp var updatedAt: Instant? = null,
    @CreatedBy var createdBy: String? = null,
    @LastModifiedBy var updatedBy: String? = null,
)
```

```kotlin
install(HibernateReactive) {
    auditorAware = ReactiveAuditorAware {
        currentUserId()
    }
    repository<UserRepository, User, Long>()
}
```

If `getCurrentAuditor()` returns `null`, auditor fields are left untouched. Bulk `@Modifying` updates
and native SQL bypass entity lifecycle handling and do not trigger auditing.

### 3.8 @Lock

Annotate derived `find...` methods or HQL `@Query` methods with `@Lock(LockModeType)` to acquire
pessimistic or optimistic locks at query time across both Spring Boot and Ktor:

```kotlin
import io.clroot.hibernate.reactive.repository.query.Lock
import jakarta.persistence.LockModeType

interface AccountRepository : CoroutineCrudRepository<Account, Long> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    suspend fun findLockedByOwnerId(ownerId: Long): Account?

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT a FROM Account a WHERE a.id = :id")
    suspend fun findByIdForUpdate(id: Long): Account?
}
```

- Write lock modes (`PESSIMISTIC_WRITE`, `PESSIMISTIC_FORCE_INCREMENT`, `OPTIMISTIC_FORCE_INCREMENT`,
  `WRITE`) run through write session operations and fail with `ReadOnlyTransactionException` inside
  read-only transactions. Read and optimistic modes (`PESSIMISTIC_READ`, `OPTIMISTIC`, `READ`, `NONE`)
  can run in read-only transactions.
- When combined with `Page` queries, the lock mode is applied only to the content query; the `COUNT`
  query runs unlocked so databases such as PostgreSQL do not reject `FOR UPDATE` alongside `COUNT(*)`.
- Combining `@Lock` with `@Modifying`, `nativeQuery = true`, or non-`find` derived queries (`exists`,
  `count`, `delete`) is rejected at startup.

## 4. Transactions

### 4.1 ReactiveTransactionExecutor

The programmatic transaction API works on both Spring Boot and Ktor. Inject it as a bean in Spring,
or use `hibernateTransactionExecutor` in Ktor.

```kotlin
class UserService(
    private val tx: ReactiveTransactionExecutor,
    private val users: UserRepository,
) {
    suspend fun rename(id: Long, name: String): User = tx.transactional {
        val user = users.findById(id) ?: error("User not found")
        user.name = name
        users.save(user)
    }

    suspend fun find(id: Long): User? = tx.readOnly {
        users.findById(id)
    }
}
```

- **`transactional {}`**: Opens a read-write transaction (default timeout `30s`). Rolls back on
  exception; flushes and commits on completion. Joins an already active outer transaction (including
  Spring `@Transactional` via `AmbientTransactionProbe`).
- **`readOnly {}`**: Opens a read-only session with `FlushMode.MANUAL` so dirty checking never
  writes changes. Any write operation inside throws `ReadOnlyTransactionException`.
- **Nested timeouts**: A nested block takes `minOf(ownTimeout, parentRemainingTimeout)`.
- **Coroutine context**: Execution runs on the owning Vert.x event loop while preserving the caller's
  coroutine context (MDC, tracing, Reactor context).

Do not launch detached coroutines (`launch` / `async` on another scope), switch dispatchers, or
perform blocking I/O inside transaction blocks. Verify with BlockHound
([chapter 6](#6-detecting-blocking-calls)).

### 4.2 @Transactional (Spring Boot only)

`@Transactional` works on `suspend` functions out of the box (both Spring Boot 3.5 and Spring Boot
4.0 auto-configure transaction management).

```kotlin
@Service
class UserService(private val users: UserRepository) {

    @Transactional
    suspend fun createUser(name: String): User = users.save(User(name = name))

    @Transactional(readOnly = true)
    suspend fun findUser(id: Long): User? = users.findById(id)

    @Transactional
    suspend fun transfer(fromId: Long, toId: Long, amount: Int) {
        val from = users.findById(fromId) ?: error("sender not found")
        val to = users.findById(toId) ?: error("receiver not found")
        from.balance -= amount
        to.balance += amount
        // Both changes roll back if anything throws.
    }
}
```

Calling `tx.transactional {}` inside `@Transactional` joins the active Spring transaction; calling a
write transaction inside `@Transactional(readOnly = true)` throws `ReadOnlyTransactionException`.

Nested `Propagation.REQUIRES_NEW` is unsupported: the parent holds its pooled connection while the
child requests a second one, risking pool exhaustion. The runtime does not reject nested calls, so
avoid them and use transaction events ([section 4.5](#45-transaction-events-spring-boot-only)) for
post-commit side effects.

### 4.3 Transaction Isolation (Spring Boot only)

`@Transactional(isolation = ...)` is enforced on the reactive connection when a transaction begins:

- **PostgreSQL**: Opens the transaction, then issues `SET TRANSACTION ISOLATION LEVEL ...` (scoped to
  the current transaction).
- **MySQL / MariaDB**: Reads the current session isolation level, issues
  `SET TRANSACTION ISOLATION LEVEL ...` for the next transaction, then begins the transaction (and
  restores the session isolation level if beginning fails).
- **Other databases**: Non-default isolation levels fail fast with
  `InvalidIsolationLevelException`.

### 4.4 Transaction Timeouts (Spring Boot only)

`@Transactional(timeout = ...)` sets a transaction deadline.

- **PostgreSQL**: In addition to deadline checks around repository calls and commit, the starter
  issues `SET LOCAL statement_timeout` with the remaining time before each repository operation and
  flush. Statements that exceed the deadline are aborted server-side, and `SET LOCAL` expires with
  the transaction.
- **Other databases**: Only application-level deadline checks around repository calls and commit
  apply; an already executing SQL statement runs to completion because Hibernate Reactive provides no
  portable query-cancellation API.

### 4.5 Transaction Events (Spring Boot only)

To use `@TransactionalEventListener`, publish events through the reactive
`TransactionalEventPublisher` bean registered by the starter (rather than `ApplicationEventPublisher`).

```kotlin
@Service
class OrderService(
    private val orders: OrderRepository,
    private val events: TransactionalEventPublisher,
) {
    @Transactional
    suspend fun placeOrder(command: PlaceOrderCommand) {
        val order = orders.save(Order.create(command))
        events.publishEvent(OrderPlaced(order.id)).awaitSingleOrNull()
    }
}

@Component
class OrderPlacedHandler {
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    fun afterCommit(event: OrderPlaced) {
        // Runs only after a successful commit.
    }
}
```

Always `awaitSingleOrNull()` (or otherwise subscribe within the reactive chain) on the `Mono`
returned by `publishEvent`; otherwise the transaction synchronization is never registered.

## 5. Loading Associations

Hibernate Reactive does not support synchronous lazy loading. Accessing an uninitialized
association throws `HR000056` (collections) or `HR000037` (entities). Load associations explicitly in
one of two ways.

### 5.1 FETCH JOIN (recommended)

```kotlin
interface ParentRepository : CoroutineCrudRepository<Parent, Long> {
    @Query("SELECT p FROM Parent p LEFT JOIN FETCH p.children WHERE p.id = :id")
    suspend fun findByIdWithChildren(id: Long): Parent?
}
```

### 5.2 fetch() (Spring Boot only)

For an already-loaded entity inside an active transaction, fetch lazy associations through
`TransactionalAwareSessionProvider`:

```kotlin
@Service
class OrderQueryService(
    private val orders: OrderRepository,
    private val sessionProvider: TransactionalAwareSessionProvider,
) {
    @Transactional(readOnly = true)
    suspend fun getOrderDetails(orderId: Long): Order {
        val order = orders.findById(orderId) ?: error("Order not found")
        sessionProvider.fetchAll(order, Order::items, Order::payments)
        return order
    }
}
```

| Method | Purpose |
| --- | --- |
| `fetch(entity, Entity::property)` | Load one association on a managed entity and return it |
| `fetchAll(entity, vararg properties)` | Load multiple associations sequentially |
| `fetchFromDetached(entity, Entity::class, Entity::property)` | Merge a detached entity and fetch one association |

## 6. Detecting Blocking Calls

Transaction blocks execute on Vert.x event loops, so any blocking call stalls every operation sharing
that loop. The library combines zero-overhead runtime guards that are always active in production
with an optional BlockHound integration for test suites.

### 6.1 Built-in Runtime Guards (Active in Production)

Even without BlockHound, the library fails fast with `IllegalStateException` when blocking reactive
operators are invoked on an event loop:

- **Mutiny (`core`, Ktor, Spring Boot)**: `ReactiveTransactionExecutor` and `ReactiveSessionProvider`
  register a caller-thread check via Mutiny's `Infrastructure` so calling
  `Uni.await().indefinitely()`, `Uni.await().atMost(...)`, or `Multi.subscribe().asIterable()` /
  `asStream()` on a Vert.x event loop throws `IllegalStateException`. In Spring Boot, this check also
  covers Reactor `NonBlocking` threads.
- **Reactor (`spring-boot-starter`, `-boot4`)**: `ReactorNonBlockingVertxThreadFactory` is
  registered via Vert.x's `VertxServiceProvider` SPI and marks non-worker Vert.x event-loop threads
  with Reactor's `NonBlocking` marker interface. Calling `Mono.block()`, `Flux.blockFirst()`,
  `blockLast()`, `toIterable()`, or `toStream()` on Vert.x event-loop threads (including
  `transactional {}`, reactive session callbacks under `@Transactional`, and shared WebFlux event
  loops with `share-event-loops: true`) throws `IllegalStateException` immediately (synchronous
  shortcuts such as `Mono.just(...).block()` and `Mono.fromCallable(...).block()` are optimized away
  by Reactor before entering its blocking subscriber).

Vert.x worker threads (`isWorker == true`) and regular threads remain unrestricted. General JVM
blocking calls (`Thread.sleep`, `runBlocking {}`, JDBC, synchronous HTTP or file I/O) have no
framework hook and still require BlockHound in tests and Vert.x's blocked-thread checker in
production.

### 6.2 BlockHound Setup (Test & Development)

The `hibernate-reactive-coroutines-blockhound` module registers Vert.x event-loop threads
(`VertxThread` / `io.vertx.core.impl.VertxThread`) as non-blocking with
[BlockHound](https://github.com/reactor/BlockHound) via `ServiceLoader` (Reactor's default
integration only watches reactor-netty threads).

```kotlin
dependencies {
    testImplementation("io.clroot:hibernate-reactive-coroutines-blockhound:2.1.0")
}

tasks.withType<Test> {
    // Required for BlockHound bytecode instrumentation on JDK 13+.
    jvmArgs(
        "-XX:+AllowRedefinitionToAddDeleteMethods",
        "-Djdk.attach.allowAttachSelf=true",
    )
}
```

### 6.3 BlockHound Usage

Install BlockHound once at test startup. Any blocking call inside a transaction block on a Vert.x
event loop throws `BlockingOperationError`.

```kotlin
class BlockingDetectionTest {
    companion object {
        @JvmStatic
        @BeforeAll
        fun installBlockHound() = BlockHound.install()
    }

    @Test
    fun `detects blocking calls inside a transaction`() = runTest {
        assertThrows<BlockingOperationError> {
            tx.transactional {
                Thread.sleep(100)
            }
        }
    }
}
```

Keep BlockHound in test and development scopes only. In production, rely on Vert.x's blocked-thread
checker ([section 1.3](#13-vertx-instance)).

## 7. Observability (Spring Boot only)

### 7.1 Micrometer Observations & Metrics

When `io.micrometer:micrometer-core` (for example via `spring-boot-starter-actuator`) and an
`ObservationRegistry` bean are present on the classpath, the Spring Boot starters automatically
register Micrometer `Observation` instrumentation and metrics for transactions, sessions, and
repository queries. `micrometer-core` remains optional—applications without Micrometer pay zero
runtime overhead.

To disable instrumentation explicitly:

```yaml
spring:
  jpa:
    properties:
      hibernate:
        reactive:
          observability:
            enabled: false
```

| Name | Type | Description | Key Tags |
| --- | --- | --- | --- |
| `hibernate.reactive.transaction.begin` | Observation / Timer | Transaction begin phase in `HibernateReactiveTransactionManager` | `read_only`, `outcome` (`success`, `error`, `cancelled`) |
| `hibernate.reactive.transaction.commit` | Observation / Timer | Transaction flush and commit phase | `outcome` (`committed`, `rolled_back`, `error`, `cancelled`), `rollback_cause`, `timed_out` |
| `hibernate.reactive.transaction.rollback` | Observation / Timer | Transaction rollback phase | `outcome` (`rolled_back`, `error`, `cancelled`), `rollback_cause` (`timeout`, `rollback_only`, `application_error`), `timed_out` |
| `hibernate.reactive.session.execution` | Observation / Timer | `ReactiveTransactionExecutor` (`transactional {}` / `readOnly {}`) execution | `mode` (`read_write`, `read_only`), `joined` (`true`, `false`), `outcome` (`success`, `timeout`, `error`) |
| `hibernate.reactive.repository.query` | Observation / Timer | Suspended repository method execution | `repository`, `method`, `kind` (`crud`, `derived`, `annotated`, `pagination`), `outcome` (`success`, `error`) |
| `hibernate.reactive.sessions.open` | Gauge | Current number of open `Mutiny.Session` instances (registered when `MeterRegistry` is present) | — |
| `hibernate.reactive.transaction.timeouts` | Counter | Number of Hibernate Reactive transactions that timed out (registered when `MeterRegistry` is present) | — |

### 7.2 Health Indicator

When Spring Boot Actuator (`spring-boot-starter-actuator`) is on the classpath, the starter
automatically registers `hibernateReactiveHealthIndicator` (a `ReactiveHealthIndicator`) against
`Mutiny.SessionFactory`. It verifies reactive database connectivity non-blockingly and exposes
`database` (when available from Hibernate's `JdbcServices` dialect) and `validationQuery` details.

```yaml
spring:
  jpa:
    properties:
      hibernate:
        reactive:
          health:
            validation-query: SELECT 1
            timeout: 5s

management:
  health:
    hibernateReactive:
      enabled: true
```

Set `management.health.hibernateReactive.enabled=false` to disable the health indicator, or define
your own `hibernateReactiveHealthIndicator` bean to replace it.
