# Hibernate Reactive Coroutines

[![Maven Central](https://img.shields.io/maven-central/v/io.clroot/hibernate-reactive-coroutines-core.svg)](https://central.sonatype.com/artifact/io.clroot/hibernate-reactive-coroutines-core)
[![CI](https://github.com/clroot/hibernate-reactive-coroutines/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/clroot/hibernate-reactive-coroutines/actions/workflows/ci.yml)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.4.21-blue.svg)](https://kotlinlang.org)
[![Hibernate Reactive](https://img.shields.io/badge/Hibernate%20Reactive-4.5.12-green.svg)](https://hibernate.org/reactive/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.5%20%7C%204.0-brightgreen.svg)](https://spring.io/projects/spring-boot)
[![Ktor](https://img.shields.io/badge/Ktor-3.5-purple.svg)](https://ktor.io)

**English** | [한국어](README.ko.md)

> Coroutine-first repositories and transaction management for Hibernate Reactive.

Write idiomatic `suspend` functions and `Flow`s without touching `Uni` or `CompletionStage`.
Spring Boot applications get full auto-configuration, `@Transactional`, and Spring Data repositories;
Ktor applications get a lightweight, Spring-free plugin with explicit wiring and Jakarta Data-based
repositories.

## Features

- **Coroutine CRUD & Derived Queries**: Standard CRUD operations plus Spring Data-style derived
  method names (`findByEmail`, `existsByStatus`, `deleteByEmail`, `First`/`Top`, `IgnoreCase`,
  nested paths) validated at startup.
- **`@Query`, `@Param`, `@Modifying`, & `@Lock`**: JPQL/HQL and read-only native SQL queries with
  named or positional parameters, DTO constructor projections, bulk updates/deletes, and
  JPA `LockModeType` pessimistic/optimistic locking.
- **Pagination, Sorting, & Auditing**: `Page`/`Slice`/`Pageable` on Spring Data,
  `Page`/`PageRequest`/`Sort`/`Order` on Ktor (Jakarta Data), and automatic auditing for
  timestamps and user IDs.
- **Flexible Transactions**: Spring `@Transactional` (including `readOnly`, `timeout`,
  `isolation`, and `@TransactionalEventListener`) and framework-neutral
  `ReactiveTransactionExecutor` (`transactional {}` / `readOnly {}`).
- **Vert.x Event-Loop Safety**: Automatic Vert.x context affinity, zero-overhead runtime guards
  that fail fast on blocking Mutiny/Reactor calls on event loops, and an optional BlockHound module
  to catch general blocking calls in tests.
- **Observability & Health**: Optional Spring Boot Micrometer `Observation`/metrics
  instrumentation for transactions, open sessions, timeouts, and repository queries, plus an
  Actuator `ReactiveHealthIndicator`.
- **CI-Verified Examples**: Runnable [Spring Boot](examples/spring-boot/README.md) and
  [Ktor](examples/ktor/README.md) demos exercised against PostgreSQL on every build.

## Architecture

```mermaid
flowchart TB
    App["Application<br/>suspend functions"] --> Spring["Spring Boot 3.5 / 4.0<br/>auto-configuration · @Transactional"]
    App --> Ktor["Ktor 3.5<br/>application plugin · explicit wiring"]
    Spring --> Repository
    Ktor --> Repository

    subgraph HRC["Hibernate Reactive Coroutines"]
        Repository["Repository Runtime<br/>CRUD · derived queries · @Query"]
        Core["Core<br/>session · transaction · coroutine context"]
        Repository --> Core
    end

    Core --> Hibernate["Hibernate Reactive · Mutiny"]
    Hibernate --> Vertx["Vert.x SQL Client"]
    Vertx --> Database[("PostgreSQL / MySQL / MariaDB")]
```

Sessions and transactions travel with the coroutine context (`ReactiveSessionContext`) or Spring's
Reactor context. Hibernate Reactive and Vert.x perform database I/O without blocking threads.

## Modules & Installation

| Module | Purpose | Use when |
| --- | --- | --- |
| `hibernate-reactive-coroutines-spring-boot-starter` | Spring Boot 3.5 auto-configuration, `@Transactional`, Spring Data | Using Spring Boot 3.5.x |
| `hibernate-reactive-coroutines-spring-boot-starter-boot4` | Spring Boot 4.0 auto-configuration, `@Transactional`, Spring Data | Using Spring Boot 4.0.x |
| `hibernate-reactive-coroutines-ktor` | Ktor 3.5 plugin, optional `ktor-server-di`, Jakarta Data contract | Using Ktor 3.5.x (no Spring runtime) |
| `hibernate-reactive-coroutines-blockhound` | Registers Vert.x event loops with BlockHound | Detecting blocking calls in tests |
| `hibernate-reactive-coroutines-core` | Session & transaction primitives (`ReactiveTransactionExecutor`) | Direct/custom integration (transitive) |
| `hibernate-reactive-coroutines-repository` | Shared query compiler & repository proxy runtime | Transitive via starters or Ktor |

```kotlin
val hrcVersion = "2.1.0"

dependencies {
    // Pick the integration module for your stack:
    implementation("io.clroot:hibernate-reactive-coroutines-spring-boot-starter:$hrcVersion")
    // implementation("io.clroot:hibernate-reactive-coroutines-spring-boot-starter-boot4:$hrcVersion")
    // implementation("io.clroot:hibernate-reactive-coroutines-ktor:$hrcVersion")

    // Reactive database driver (e.g., PostgreSQL):
    runtimeOnly("io.vertx:vertx-pg-client:5.1.10")
    // If using Ktor with PostgreSQL SCRAM authentication, also add:
    // runtimeOnly("com.ongres.scram:scram-client:3.4")

    // Optional: detect blocking calls on Vert.x event loops in tests
    testImplementation("io.clroot:hibernate-reactive-coroutines-blockhound:$hrcVersion")
}
```

Requires **Java 21+**. Supports **Spring Boot 3.5.x / 4.0.x**, **Ktor 3.5.x**, and
**Hibernate Reactive 4.5.x**. Check the Maven Central badge above for the latest release.

## Spring Boot Quick Start

`User` is a standard JPA entity (`@Entity`). The starter scans the `@SpringBootApplication`
package for interfaces extending Spring Data's `CoroutineCrudRepository` and registers them as
beans automatically—no `@Repository` annotation needed.

```kotlin
import io.clroot.hibernate.reactive.repository.query.Query
import org.springframework.data.repository.kotlin.CoroutineCrudRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

interface UserRepository : CoroutineCrudRepository<User, Long> {
    suspend fun findByEmail(email: String): User?

    @Query("FROM User u WHERE u.active = true ORDER BY u.name")
    suspend fun findActiveUsers(): List<User>
}

@Service
class UserService(private val users: UserRepository) {
    @Transactional
    suspend fun create(user: User): User = users.save(user)

    @Transactional(readOnly = true)
    suspend fun findByEmail(email: String): User? = users.findByEmail(email)
}
```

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
```

The starter configures the `Vertx` instance, `SessionFactory` / `Mutiny.SessionFactory`,
`HibernateReactiveTransactionManager`, `ReactiveTransactionExecutor`, `TransactionalEventPublisher`,
and all repository beans.

## Ktor Quick Start

Ktor has no Spring Data dependency, so repositories extend this library's own
`CoroutineCrudRepository` and are registered explicitly on the `HibernateReactive` plugin.

```kotlin
import io.clroot.hibernate.reactive.ktor.HibernateReactive
import io.clroot.hibernate.reactive.ktor.hibernateRepository
import io.clroot.hibernate.reactive.ktor.hibernateTransactionExecutor
import io.clroot.hibernate.reactive.repository.CoroutineCrudRepository
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing

interface UserRepository : CoroutineCrudRepository<User, Long> {
    suspend fun findByEmail(email: String): User?
}

fun Application.module() {
    install(HibernateReactive) {
        database {
            url = "postgresql://localhost:5432/mydb"
            username = "user"
            password = "password"
            schemaGeneration = "validate"
        }
        repository<UserRepository, User, Long>()
    }

    val users = hibernateRepository<UserRepository>()
    val tx = hibernateTransactionExecutor

    routing {
        post("/users") {
            val user = call.receive<User>()
            val saved = tx.transactional { users.save(user) }
            call.respond(saved)
        }
        get("/users/{email}") {
            val email = call.parameters["email"] ?: return@get call.respond(HttpStatusCode.BadRequest)
            val found = tx.readOnly { users.findByEmail(email) }
            call.respond(found ?: HttpStatusCode.NotFound)
        }
    }
}
```

The Ktor plugin never opens a transaction per HTTP request. Wrap multi-step work in
`tx.transactional {}` or `tx.readOnly {}`.

## Key Constraints & Good to Know

- **`Flow` is cold, not streaming**: Repository `Flow<T>` methods (`findAll()`, `findAllById()`,
  `saveAll()`) load the complete result into memory before emitting items. Use pagination for large
  datasets.
- **No synchronous lazy loading**: Touching an uninitialized association raises `HR000056`
  (collection) or `HR000037` (entity). Load associations with `LEFT JOIN FETCH` or, on Spring Boot,
  `TransactionalAwareSessionProvider.fetch()` / `fetchAll()`.
- **No nested `Propagation.REQUIRES_NEW`**: Top-level `REQUIRES_NEW` works, but nested calls hold
  the parent connection while acquiring a second one and can exhaust the pool. Use
  `TransactionalEventPublisher` + `@TransactionalEventListener` for post-commit work instead.
- **Never block event-loop threads**: Transaction blocks execute on Vert.x event loops. Keep
  blocking I/O and `launch`/`async` dispatcher switches out of transaction blocks, and verify with
  the BlockHound module in tests.
- **Spring Boot 3 coexistence**: Spring Framework 6 cannot run Hibernate ORM 7, so
  `hibernate-reactive-coroutines-spring-boot-starter` cannot share a Boot 3 application with
  `spring-boot-starter-data-jpa`. Split persistence into separate modules or upgrade to Spring
  Boot 4.

## Documentation

- [Usage Guide](docs/usage-guide.md) — Spring Boot & Ktor setup, SSL, event-loop sharing,
  repositories, derived queries, `@Query`, transactions, timeouts/isolation, association fetching,
  and BlockHound
- [Migration Guide](docs/migration.md) — Spring Data JPA compatibility matrix, step-by-step
  migration, behavioral differences, and checklist
- [Internals](docs/internals.md) — module architecture, coroutine session propagation, Vert.x
  thread affinity, transaction lifecycle, and repository proxy runtime
- Examples: [Spring Boot](examples/spring-boot/README.md) · [Ktor](examples/ktor/README.md)

## Contributing

Issues, pull requests, and commits follow the repository conventions in
[`.github/ISSUE_TEMPLATE/`](.github/ISSUE_TEMPLATE/),
[`.github/pull_request_template.md`](.github/pull_request_template.md), and
[`.gitmessage`](.gitmessage).

## License

[MIT License](LICENSE)
