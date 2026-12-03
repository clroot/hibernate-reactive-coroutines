# Internals

**English** | [한국어](internals.ko.md)

How sessions and transactions travel across coroutines, and how a repository proxy turns a method
call into an executed query. For user-facing configuration and APIs, see the
[Usage Guide](usage-guide.md).

## 1. Modules

```mermaid
flowchart TB
    subgraph Integrations["Integrations"]
        Boot3["spring-boot-starter<br/>(Boot 3.5)"]
        Boot4["spring-boot-starter-boot4<br/>(Boot 4.0)"]
        Ktor["ktor<br/>(Ktor 3.5)"]
    end

    subgraph Shared["Shared"]
        Repository["repository<br/>proxy runtime · query parser · Jakarta Data contract"]
        Core["core<br/>session context · transaction executor · session provider"]
    end

    BlockHound["blockhound<br/>BlockHound integration for Vert.x event loops"]

    Boot3 --> Repository
    Boot4 --> Repository
    Ktor --> Repository
    Repository --> Core
    Core --> HR["Hibernate Reactive · Mutiny · Vert.x"]
    BlockHound -.-> HR
```

| Module | Responsibility | Key dependencies |
| --- | --- | --- |
| `core` | `ReactiveSessionContext`, `ReactiveTransactionExecutor`, `ReactiveSessionProvider`, `AmbientTransactionProbe` | Hibernate Reactive, Mutiny Kotlin, Vert.x, kotlinx.coroutines |
| `repository` | Repository proxy runtime, derived-query parser/HQL compiler, `@Query`/`@Param`/`@Modifying`, Jakarta Data `CoroutineCrudRepository`, `ReactiveAuditorAware` | `core`, Jakarta Data API |
| `spring-boot-starter`, `-boot4` | Auto-configuration, `@Transactional` manager, isolation/timeout configurers, Spring Data adapters, auditing, WebFlux loop sharing | `repository`, Spring Boot BOM |
| `ktor` | `HibernateReactive` plugin, resource ownership, optional `ktor-server-di` bridge, user auditing | `repository`, Ktor Server |
| `blockhound` | Marks `VertxThread` event loops as non-blocking for BlockHound | BlockHound, Vert.x |

Both Spring starters cross-compile the shared `hibernate-reactive-coroutines-spring-boot-starter-common/src`
tree against their respective Spring Boot BOMs (`verifyStarterSourceLayout` enforces single
ownership). Only `AutoConfiguration.imports`—and Boot 4's
`HibernateReactiveTransactionManagementAutoConfiguration`—live inside the versioned modules.
Classes that differ between Boot 3 and Boot 4 (such as WebFlux server auto-configuration classes)
are referenced by string name.

## 2. Sessions and the Coroutine Context

### 2.1 ReactiveSessionContext

`ReactiveSessionContext` is a `CoroutineContext.Element` carrying the active Hibernate Reactive
session across suspension points inside a `withContext(context)` block:

| Field | Meaning |
| --- | --- |
| `session` | Shared `Mutiny.Session` |
| `mode` | `READ_ONLY` or `READ_WRITE` |
| `timeout` | Remaining time budget for the block |
| `startTimeNanos` | Monotonic start time (`MonotonicClock.nanoTime()`, defaulting to `System.nanoTime()`) |

`currentContextOrNull()` and `currentSessionOrNull()` inspect the current coroutine context and
return `null` outside a session block.

### 2.2 Vert.x Thread Affinity

A Hibernate Reactive session is bound to the Vert.x event-loop thread that opened it; using it from
another thread throws `HR000069`. Every code path that opens or uses a session preserves that thread
affinity:

- `ReactiveTransactionExecutor` captures `Vertx.currentContext()` inside the `withTransaction` /
  `withSession` callback and launches the block on `requireVertxContext().dispatcher()`.
- Spring's `MutinySessionHolder` stores the `Vertx` `Context` captured during `doBegin`, and both
  `HibernateReactiveTransactionManager` (`runOnVertxContext`) and `TransactionalAwareSessionProvider`
  dispatch work onto that context.

Switching dispatchers or `launch`ing a detached coroutine inside a transaction block breaks this
affinity.

In addition, `MutinyBlockingGuard` (wired by `ReactiveTransactionExecutor`, `ReactiveSessionProvider`,
and the Spring Boot integration) installs Mutiny's `canCallerThreadBeBlocked` check so Mutiny
blocking operators fail fast on Vert.x event-loop threads (and Reactor `NonBlocking` threads in
Spring Boot). In Spring Boot starters, `ReactorNonBlockingVertxThreadFactory` is registered via
Vert.x's `VertxServiceProvider` SPI so non-worker `VertxThread` instances implement Reactor's
`NonBlocking` marker interface, making `Mono.block()` and related calls fail fast as well.

### 2.3 ReactiveSessionOperations

The repository runtime obtains sessions solely through `read` and `write` on
`ReactiveSessionOperations`. Two implementations exist side by side (they do not subclass one
another):

- **`ReactiveSessionProvider`** (`core`, used by Ktor and standalone `core` users):
  1. Reuses `ReactiveSessionContext` if present in the coroutine context (`write` inside `READ_ONLY`
     throws `ReadOnlyTransactionException`).
  2. Otherwise opens a short-lived `withSession` (`read`) or `withTransaction` (`write`).
- **`TransactionalAwareSessionProvider`** (`spring-boot-starter`, replaces `ReactiveSessionProvider`
  for Spring repositories):
  1. Checks Spring's `ReactorContext` + `TransactionSynchronizationManager` for an active
     `MutinySessionHolder` and runs on the holder's Vert.x dispatcher, enforcing deadlines.
  2. Falls back to a coroutine `ReactiveSessionContext` (from `ReactiveTransactionExecutor`).
  3. Otherwise opens a standalone `withSession` / `withTransaction`.

## 3. Transactions

### 3.1 ReactiveTransactionExecutor

Both `transactional {}` and `readOnly {}` delegate to `executeInSession`:

```mermaid
flowchart TB
    Start["transactional / readOnly called"] --> Parent{"ReactiveSessionContext<br/>in coroutine context?"}
    Parent -- yes --> Promote{"write requested inside<br/>a read-only context?"}
    Promote -- yes --> Reject["ReadOnlyTransactionException"]
    Promote -- no --> Join["Join existing session<br/>(timeout = min(own, parent remaining))"]
    Parent -- no --> Probe{"AmbientTransactionProbe<br/>detects outer transaction?"}
    Probe -- yes --> Join
    Probe -- no --> Open["Open new session<br/>withTransaction or withSession"]
    Open --> Dispatch["Switch to Vert.x dispatcher"]
    Dispatch --> Context["Run block with ReactiveSessionContext"]
    Context --> Done["Commit or roll back, close session"]
```

`AmbientTransactionProbe` lets `core` detect an outer Spring `@Transactional` without depending on
Spring (`SpringAmbientTransactionProbe` reads `TransactionSynchronizationManager` via
`ReactorContext`). Without it, calling `tx.transactional {}` inside `@Transactional` would open a
second, disconnected session.

When opening a new session, `callerContext = currentCoroutineContext().minusKey(Job)` is combined
with the Vert.x dispatcher so MDC, tracing, and `ReactorContext` survive inside the block.
`readOnly {}` configures `setDefaultReadOnly(true)` and `FlushMode.MANUAL`.

### 3.2 Spring: HibernateReactiveTransactionManager

`@Transactional` is backed by `HibernateReactiveTransactionManager` (extending Spring's
`AbstractReactiveTransactionManager`). Transaction state lives in `MutinySessionHolder`, bound to
`TransactionSynchronizationManager` and propagated via Reactor context.

| Phase | Behavior |
| --- | --- |
| `doBegin` | Opens a `Mutiny.Session`, captures `Vertx.currentContext()`, creates `MutinySessionHolder`, applies `TransactionIsolationConfigurer.begin` and `TransactionTimeoutConfigurer.configure`, sets `isDefaultReadOnly`, and binds the holder. |
| Block execution | Repository operations go through `TransactionalAwareSessionProvider` on the holder's Vert.x dispatcher. |
| `doCommit` | If marked `rollbackOnly` (and not timed out), rolls back and throws `UnexpectedRollbackException`. Otherwise checks deadline, refreshes `statement_timeout`, calls `session.flush()`, and commits (rolling back on timeout or flush error). |
| `doRollback` | Rolls back the reactive connection on the holder's Vert.x context. |
| `doCleanupAfterCompletion` | Unbinds the holder and closes the `Mutiny.Session` on its Vert.x context. |

On `Propagation.REQUIRES_NEW`, `doSuspend` unbinds the parent holder and a new session/connection is
opened. Because the parent keeps its connection open while waiting, nested `REQUIRES_NEW` can drain
the pool under load and is unsupported.

### 3.3 Isolation and Timeouts

- **Isolation (`TransactionIsolationConfigurer`)**: On PostgreSQL, `SET TRANSACTION ISOLATION LEVEL`
  runs right after `beginTransaction()`. On MySQL/MariaDB, the current `@@SESSION.transaction_isolation`
  (falling back to `tx_isolation`) is read first, `SET TRANSACTION ISOLATION LEVEL` configures the
  next transaction, `beginTransaction()` runs, and any failure restores the session isolation.
  Unsupported databases throw `InvalidIsolationLevelException`.
- **Timeouts (`TransactionTimeoutConfigurer` + `MutinySessionHolder`)**:
  - *Application level*: `MutinySessionHolder` tracks `startTimeNanos` and `timeout`;
    `TransactionalAwareSessionProvider` and `doCommit` fail with `TransactionTimedOutException` /
    `UnexpectedRollbackException` when remaining budget reaches zero.
  - *Database level (PostgreSQL)*: `TransactionTimeoutConfigurer` issues
    `SET LOCAL statement_timeout = <remainingMs>` (ceiling, minimum `1` ms) on `doBegin`, before each
    repository operation in `TransactionalAwareSessionProvider`, and before `session.flush()` in
    `doCommit`. `SET LOCAL` expires automatically when the transaction ends.
  - `ReactiveTransactionExecutor` remains framework-neutral and enforces timeouts via coroutine
    `withTimeout`.

## 4. Repository Runtime

### 4.1 Shared Architecture

All proxy dispatch, CRUD, query execution, and pagination logic resides in `repository`. Spring Boot
and Ktor plug in discovery, query metadata parsing, paging adapters, and entity lifecycle hooks:

```mermaid
flowchart LR
    subgraph Spring["Spring Boot"]
        Registrar["HibernateReactiveRepositoryRegistrar<br/>classpath scan"] --> FactoryBean["HibernateReactiveRepositoryFactoryBean"]
        FactoryBean --> SpringParser["QueryMethodParser"]
        FactoryBean --> SpringAdapter["SpringRepositoryRuntimeAdapter<br/>Pageable · Page · Slice · Sort"]
    end

    subgraph KtorSide["Ktor"]
        Plugin["HibernateReactive plugin<br/>explicit registration"] --> JDFactory["JakartaDataRepositoryFactory"]
        JDFactory --> JDParser["JakartaDataQueryMethodParser"]
        JDFactory --> JDAdapter["JakartaDataRepositoryRuntimeAdapter<br/>PageRequest · Page · Sort · Order"]
    end

    SpringParser --> Prepared["PreparedRepositoryQuery"]
    JDParser --> Prepared
    Prepared --> Handler["RepositoryInvocationHandler"]
    SpringAdapter --> Handler
    JDAdapter --> Handler
    Handler --> Ops["CrudOperations · QueryOperations · PaginationOperations"]
    Ops --> Session["ReactiveSessionOperations<br/>read / write"]
```

| Extension point | Role | Spring Boot | Ktor |
| --- | --- | --- | --- |
| `PreparedRepositoryQuery` | Pre-parsed method metadata | `QueryMethodParser` | `JakartaDataQueryMethodParser` |
| `RepositoryRuntimeAdapter` | Adapts framework paging/sorting to neutral types | `SpringRepositoryRuntimeAdapter` | `JakartaDataRepositoryRuntimeAdapter` |
| `RepositoryEntityLifecycle` | New-entity check & pre-save auditing | `SpringRepositoryEntityLifecycle` (`Persistable`, `ReactiveAuditingHandler`) | `AuditingEntityLifecycle` |

When `RepositoryEntityLifecycle.isNew` returns `null`, `EntityStateDetector` checks whether
`@Version` is `null` (if present), or whether `@Id` is `null` or a primitive zero default.

### 4.2 Startup Preparation

Before creating a JDK dynamic proxy via `RepositoryFactory`, the integration parser scans declared
repository methods using `RepositoryMethodScanner` and validates:

- Method is `suspend` (or one of the base `Flow` methods: `findAll`, `findAllById`, `saveAll`)
- No duplicate method name + parameter arity overloads
- Every derived-query property path resolves on the entity class hierarchy (`PropertyPathResolver`)
- `@Query` parameter style is pure named or contiguous `?1..N`, with no dollar-quoted strings or
  SQL comments (`QueryParameterParser`)
- `@Modifying` return type (`Int`, `Long`, `Unit`) matches a modifying statement and is not native
- `Page`-returning `@Query` without `countQuery` is supported by `CountQueryDeriver`
- Native `@Query` does not accept `Sort` or sorted `Pageable`/`PageRequest`

Any violation aborts application startup.

### 4.3 Proxy Invocation

`RepositoryInvocationHandler` receives every proxy call and distinguishes `suspend` methods by
checking whether the last argument is a `kotlin.coroutines.Continuation`:

1. `toString`, `hashCode`, `equals` are handled directly on the proxy.
2. Non-`suspend` `Flow` base methods (`findAll`, `findAllById`, `saveAll`) return a cold `Flow` that
   collects the full query/save result in memory before emitting.
3. `suspend` calls dispatch to `CrudOperations` (for base methods) or `QueryOperations` /
   `PaginationOperations` (via the pre-built `PreparedRepositoryQuery` map).

Before execution, `RepositoryRuntimeAdapter.adaptArguments` strips paging/sorting parameters into
`RepositoryInvocationArguments`, and `createPage` / `createSlice` converts `RepositoryPage` /
`RepositorySlice` back into Spring Data or Jakarta Data types.

### 4.4 Derived Query Parsing & HQL Compilation

`DerivedQueryParser` parses method names into a `DerivedQuery` tree (OR-joined `Conjunction`s of
`QueryPredicate`s) and validates properties against the entity hierarchy using longest-prefix-first
camelCase resolution:

```text
findAllByStatusAndNameContainingOrderByCreatedAtDesc
│         │      │   │           │       │
│         │      │   │           │       └─ order: createdAt DESC
│         │      │   │           └─ keyword: OrderBy
│         │      │   └─ keyword: Containing
│         │      └─ property: name
│         └─ keyword: And
└─ prefix: findAllBy (QuerySubject.FIND)
```

`DerivedQueryHqlCompiler` compiles the `DerivedQuery` into HQL with named parameters (`:p0`, `:p1`,
...). Dynamic `Sort`/`Order` arguments override any `OrderBy` in the method name:

```sql
FROM Entity e WHERE (e.status = :p0 AND e.name LIKE :p1 ESCAPE '\') ORDER BY e.createdAt DESC
```

When `distinct = true`, the compiler prepends `SELECT DISTINCT e`. It also generates the `COUNT`,
`existsBy` (`SELECT 1 FROM ...`), and `deleteBy` (`FROM ... WHERE ...`) variants.

### 4.5 @Query and Count Derivation

- `QueryParameterParser` validates parameter syntax (`:name` vs `?1..N`), rejects mixed styles, bare
  `?`, dollar-quoted literals, `--` line comments, and nested `/* ... */` comments.
- `CountQueryDeriver` derives `SELECT COUNT(*) ...` (or `SELECT COUNT(DISTINCT alias) ...`) when
  an entity query has no joins (explicit or implicit multi-segment paths), projections, `GROUP BY`,
  `HAVING`, set operations, pagination clauses, or parameterized/complex `ORDER BY`.
- `QueryAliasResolver` qualifies dynamic `Sort` properties with the root entity alias and restricts
  them to validated root property paths.

## 5. Ktor Plugin Lifecycle

On `install(HibernateReactive)`, the plugin constructs resources in order:

1. **Vert.x**: Uses configured `vertx`, else discovers the `Vertx` service from an external
   `sessionFactory` via Hibernate Reactive's `Implementor` SPI, else creates an owned `Vertx.vertx()`.
   Fails if both `vertx` and `sessionFactory` are set to different instances.
2. **SessionFactory**: Uses external `sessionFactory`, else builds an owned `Mutiny.SessionFactory`
   from `database {}` (stripping `jdbc:`) and registered entity classes via
   `ReactiveServiceRegistryBuilder`.
3. **Core operations**: Instantiates `ReactiveSessionProvider` and `ReactiveTransactionExecutor`.
4. **Repositories**: Creates proxies with `JakartaDataRepositoryFactory` and
   `AuditingEntityLifecycle(config.auditorAware)`. Entity names resolve in order: explicit
   `entityName`, `@Entity(name)`, simple class name.
5. **Optional DI**: If `dependencyInjection = true`, `KtorDependencyInjectionBridge` registers
   repositories and resources (`ktor-server-di` is `compileOnly`).

If any step fails, already-created owned resources are closed immediately and the exception is
rethrown. On `ApplicationStopping`, `HibernateReactiveResources.close()` runs once via `AtomicBoolean`,
closing the session factory first and then Vert.x (external resources are closed only when
`closeExternalSessionFactory` or `closeExternalVertx` is `true`).

## 6. Spring Auto-configuration

`HibernateReactiveAutoConfiguration` activates when `Mutiny.SessionFactory` is on the classpath.
Beans use `@ConditionalOnMissingBean` so user-defined beans take precedence.

| Bean | Role |
| --- | --- |
| `Vertx` | Built from `hibernate.reactive.vertx` settings |
| `hibernateSessionFactory` | Hibernate `SessionFactory` with managed class scanning, URL translation, JPA passthrough, and SSL |
| `Mutiny.SessionFactory` (`reactiveSessionFactory`) | Unwrapped Mutiny `SessionFactory` |
| `ReactiveSessionProvider` | Default `core` session provider |
| `AmbientTransactionProbe` | `SpringAmbientTransactionProbe` |
| `ReactiveTransactionExecutor` | Executor wired with `SpringAmbientTransactionProbe` |
| `ReactiveTransactionManager` | `HibernateReactiveTransactionManager` |
| `TransactionalEventPublisher` | Reactive publisher for `@TransactionalEventListener` |
| `TransactionalAwareSessionProvider` | Session provider used by Spring repositories and `fetch*()` |

Additional auto-configurations:

- **Transaction management (Boot 4)**: `HibernateReactiveTransactionManagementAutoConfiguration`
  enables `@EnableTransactionManagement` when no `AbstractTransactionManagementConfiguration` bean
  exists (Boot 3 provides this through its own auto-configuration).
- **Repository registration**: `HibernateReactiveRepositoryAutoConfiguration` registers
  `HibernateReactiveRepositoryRegistrar`, scanning `@SpringBootApplication` packages for
  `CoroutineCrudRepository` subinterfaces and creating `HibernateReactiveRepositoryFactoryBean`
  definitions. `@EnableHibernateReactiveRepositories` replaces the registrar with explicit packages.
- **Auditing**: `AuditingAutoConfiguration` registers `ReactiveAuditingHandler` (failing if more than
  one `ReactiveAuditorAware` bean exists). `SpringRepositoryEntityLifecycle.beforeSave` populates
  `@CreatedBy`/`@LastModifiedBy`, while `AuditingEntityListener` populates
  `@CreatedDate`/`@LastModifiedDate` on `@PrePersist`/`@PreUpdate`.
- **Event-loop sharing**: `VertxEventLoopSharingAutoConfiguration` activates when
  `spring.jpa.properties.hibernate.reactive.vertx.share-event-loops=true` in a reactive web app
  and supplies a `ReactorResourceFactory` backed by `VertxLoopResources` before Boot 3/4's Netty
  server auto-configurations run.
- **Database initialization ordering**: `HibernateReactiveDependsOnDatabaseInitializationDetector`
  (registered in `META-INF/spring.factories`) reports `org.hibernate.SessionFactory` and
  `Mutiny.SessionFactory` beans so Spring Boot orders Liquibase, Flyway, and SQL script initializers
  before session factory creation; `HibernateReactiveAutoConfiguration` also conditionally imports
  `DatabaseInitializationDependencyConfigurer`.
- **Observability**: `HibernateReactiveObservabilityAutoConfiguration` activates when
  `ObservationRegistry` and `MeterRegistry` are on the classpath (and `observability.enabled` is
  not `false`), registering `MicrometerHibernateReactiveObserver` to implement the Micrometer-free
  `@InternalHrcApi` hooks (`ReactivePersistenceObserver`, `RepositoryQueryObserver`) and
  `TransactionManagerObserver`.
- **Health indicator**: `HibernateReactiveHealthProbe` runs the configured native validation query
  with a reactive timeout against `Mutiny.SessionFactory`. Each versioned starter supplies a thin
  `HibernateReactiveHealthContributorAutoConfiguration` targeting Boot 3 (`actuate.health`) or
  Boot 4 (`boot.health.contributor`).
