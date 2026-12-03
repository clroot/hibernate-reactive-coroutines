# Hibernate Reactive Coroutines

[![Maven Central](https://img.shields.io/maven-central/v/io.clroot/hibernate-reactive-coroutines-core.svg)](https://central.sonatype.com/artifact/io.clroot/hibernate-reactive-coroutines-core)
[![CI](https://github.com/clroot/hibernate-reactive-coroutines/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/clroot/hibernate-reactive-coroutines/actions/workflows/ci.yml)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.4.21-blue.svg)](https://kotlinlang.org)
[![Hibernate Reactive](https://img.shields.io/badge/Hibernate%20Reactive-4.5.12-green.svg)](https://hibernate.org/reactive/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.5%20%7C%204.0-brightgreen.svg)](https://spring.io/projects/spring-boot)
[![Ktor](https://img.shields.io/badge/Ktor-3.5-purple.svg)](https://ktor.io)

[English](README.md) | **한국어**

> Hibernate Reactive를 Kotlin Coroutines답게 사용하는 리포지토리와 트랜잭션 라이브러리입니다.

`Uni`나 `CompletionStage`를 직접 다루지 않고, `suspend` 함수와 `Flow`만으로 데이터베이스에
접근합니다. Spring Boot에서는 자동 설정·`@Transactional`·Spring Data 리포지토리를 제공하고,
Ktor에서는 Spring 의존성이 없는 경량 플러그인과 Jakarta Data 기반 리포지토리를 제공합니다.

## 핵심 기능

- **코루틴 CRUD 및 파생 쿼리**: 기본 CRUD와 Spring Data 방식의 메서드 이름 기반 쿼리
  (`findByEmail`, `existsByStatus`, `deleteByEmail`, `First`/`Top`, `IgnoreCase`, 중첩 경로 등)를
  지원하며 기동 시점에 검증합니다.
- **`@Query`, `@Param`, `@Modifying`, `@Lock`**: 이름·위치 파라미터, DTO 생성자 프로젝션,
  벌크 수정/삭제, 읽기 전용 Native SQL, JPA `LockModeType` 기반 비관적·낙관적 락을 지원합니다.
- **페이지네이션·정렬·Auditing**: Spring Data(`Page`, `Slice`, `Pageable`)와 Ktor Jakarta Data
  (`Page`, `PageRequest`, `Sort`, `Order`), 그리고 생성/수정 시각과 사용자 자동 기록을 제공합니다.
- **유연한 트랜잭션**: Spring `@Transactional`(`readOnly`, `timeout`, `isolation`,
  `@TransactionalEventListener` 포함)과 프레임워크 중립적인 `ReactiveTransactionExecutor`
  (`transactional {}` / `readOnly {}`)를 모두 지원합니다.
- **Vert.x 이벤트 루프 안전성**: Vert.x 컨텍스트 스레드 고정을 자동으로 유지하고 이벤트 루프
  상의 Mutiny·Reactor 블로킹 호출을 런타임에 즉시 차단하며, 테스트에서 일반 블로킹 호출을
  탐지하는 BlockHound 모듈을 제공합니다.
- **관측성 및 헬스 체크**: Spring Boot에서 선택적으로 활성화되는 트랜잭션·열린 세션·타임아웃·
  리포지토리 쿼리용 Micrometer `Observation`/메트릭 계측과 Actuator `ReactiveHealthIndicator`를
  제공합니다.
- **CI 검증 예제**: 매 빌드마다 PostgreSQL을 대상으로 검증하는
  [Spring Boot](examples/spring-boot/README.md) 및 [Ktor](examples/ktor/README.md) 실행형 데모를
  포함합니다.

## 아키텍처

```mermaid
flowchart TB
    App["애플리케이션<br/>suspend 함수"] --> Spring["Spring Boot 3.5 / 4.0<br/>자동 설정 · @Transactional"]
    App --> Ktor["Ktor 3.5<br/>애플리케이션 플러그인 · 명시적 구성"]
    Spring --> Repository
    Ktor --> Repository

    subgraph HRC["Hibernate Reactive Coroutines"]
        Repository["Repository Runtime<br/>CRUD · 파생 쿼리 · @Query"]
        Core["Core<br/>세션 · 트랜잭션 · 코루틴 컨텍스트"]
        Repository --> Core
    end

    Core --> Hibernate["Hibernate Reactive · Mutiny"]
    Hibernate --> Vertx["Vert.x SQL Client"]
    Vertx --> Database[("PostgreSQL / MySQL / MariaDB")]
```

세션과 트랜잭션은 코루틴 컨텍스트(`ReactiveSessionContext`) 또는 Spring Reactor 컨텍스트를 따라
전파되며, 실제 DB I/O는 Hibernate Reactive와 Vert.x가 논블로킹으로 처리합니다.

## 모듈 구성 및 설치

| 모듈 | 역할 | 사용 대상 |
| --- | --- | --- |
| `hibernate-reactive-coroutines-spring-boot-starter` | Spring Boot 3.5 자동 설정, `@Transactional`, Spring Data | Spring Boot 3.5.x |
| `hibernate-reactive-coroutines-spring-boot-starter-boot4` | Spring Boot 4.0 자동 설정, `@Transactional`, Spring Data | Spring Boot 4.0.x |
| `hibernate-reactive-coroutines-ktor` | Ktor 3.5 플러그인, 선택적 `ktor-server-di`, Jakarta Data 계약 | Ktor 3.5.x (Spring 비의존) |
| `hibernate-reactive-coroutines-blockhound` | Vert.x 이벤트 루프를 BlockHound 감시 대상에 등록 | 테스트 환경 블로킹 호출 탐지 |
| `hibernate-reactive-coroutines-core` | 세션·트랜잭션 기본 계층 (`ReactiveTransactionExecutor`) | 직접/커스텀 통합 (전이 의존) |
| `hibernate-reactive-coroutines-repository` | 공통 쿼리 컴파일러 및 리포지토리 프록시 런타임 | 스타터/Ktor 통해 전이 포함 |

```kotlin
val hrcVersion = "2.1.0"

dependencies {
    // 사용 환경에 맞는 통합 모듈 하나를 선택하세요:
    implementation("io.clroot:hibernate-reactive-coroutines-spring-boot-starter:$hrcVersion")
    // implementation("io.clroot:hibernate-reactive-coroutines-spring-boot-starter-boot4:$hrcVersion")
    // implementation("io.clroot:hibernate-reactive-coroutines-ktor:$hrcVersion")

    // 리액티브 데이터베이스 드라이버 (예: PostgreSQL):
    runtimeOnly("io.vertx:vertx-pg-client:5.1.10")
    // Ktor에서 PostgreSQL SCRAM 인증을 사용한다면 함께 추가하세요:
    // runtimeOnly("com.ongres.scram:scram-client:3.4")

    // 선택 사항: 테스트에서 Vert.x 이벤트 루프 블로킹 호출 탐지
    testImplementation("io.clroot:hibernate-reactive-coroutines-blockhound:$hrcVersion")
}
```

**Java 21 이상**이 필요하며 **Spring Boot 3.5.x / 4.0.x**, **Ktor 3.5.x**,
**Hibernate Reactive 4.5.x**를 지원합니다. 최신 릴리스 버전은 위 Maven Central 배지에서 확인할 수
있습니다.

## Spring Boot 빠른 시작

`User`는 일반 JPA 엔티티(`@Entity`)입니다. 스타터가 `@SpringBootApplication` 패키지를 스캔해
Spring Data `CoroutineCrudRepository`를 상속한 인터페이스를 자동으로 빈 등록하므로 `@Repository`를
붙이지 않아도 됩니다.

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

스타터가 `Vertx` 인스턴스, `SessionFactory` / `Mutiny.SessionFactory`,
`HibernateReactiveTransactionManager`, `ReactiveTransactionExecutor`, `TransactionalEventPublisher`,
리포지토리 빈을 자동으로 구성합니다.

## Ktor 빠른 시작

Ktor 모듈은 Spring Data에 의존하지 않으므로, 라이브러리가 제공하는 `CoroutineCrudRepository`를
상속하고 `HibernateReactive` 플러그인에 리포지토리를 명시적으로 등록합니다.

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

Ktor 플러그인은 HTTP 요청마다 트랜잭션을 자동으로 열지 않습니다. 여러 작업을 묶으려면 위 예시처럼
`tx.transactional {}` 또는 `tx.readOnly {}`로 경계를 직접 감싸세요.

## 알아두어야 할 제약

- **`Flow`는 cold이지만 스트리밍이 아닙니다**: `findAll()`, `findAllById()`, `saveAll()`의
  `Flow<T>`는 collect 시점에 전체 결과를 메모리에 적재한 뒤 방출합니다. 큰 테이블은 페이지네이션을
  사용하세요.
- **동기 Lazy Loading 미지원**: 초기화되지 않은 연관관계에 접근하면 컬렉션은 `HR000056`, 엔티티는
  `HR000037` 예외가 발생합니다. `LEFT JOIN FETCH`나 Spring Boot의
  `TransactionalAwareSessionProvider.fetch()` / `fetchAll()`로 명시적으로 불러오세요.
- **중첩 `Propagation.REQUIRES_NEW` 미지원**: 최상위 호출에서는 동작하지만, 중첩 호출은 부모가
  커넥션을 쥔 채 자식이 새 커넥션을 요청해 풀을 고갈시킬 수 있습니다. 커밋 이후 작업은
  `TransactionalEventPublisher` + `@TransactionalEventListener`를 사용하세요.
- **이벤트 루프 블로킹 금지**: 트랜잭션 블록은 Vert.x 이벤트 루프에서 실행됩니다. 블로킹 I/O나
  `launch`/`async`로 스레드를 이탈하지 말고, 테스트에서 BlockHound 모듈로 검증하세요.
- **Spring Boot 3 공존 불가**: Spring Framework 6은 Hibernate ORM 7을 실행할 수 없으므로,
  Boot 3 앱에서 `hibernate-reactive-coroutines-spring-boot-starter`와
  `spring-boot-starter-data-jpa`를 함께 쓸 수 없습니다. 모듈을 분리하거나 Spring Boot 4를
  사용하세요.

## 문서

- [사용 가이드](docs/usage-guide.ko.md) — Spring Boot·Ktor 설정, SSL, 이벤트 루프 공유, 리포지토리,
  파생 쿼리, `@Query`, 트랜잭션, 타임아웃·격리 수준, 연관관계 로딩, BlockHound
- [마이그레이션 가이드](docs/migration.ko.md) — Spring Data JPA 호환 범위, 단계별 전환 절차,
  동작 차이, 체크리스트
- [내부 동작](docs/internals.ko.md) — 모듈 아키텍처, 코루틴 세션 전파, Vert.x 스레드 고정,
  트랜잭션 생명주기, 리포지토리 프록시 런타임
- 실행형 예제: [Spring Boot](examples/spring-boot/README.md) · [Ktor](examples/ktor/README.md)

## 기여

이슈 등록, PR 작성, 커밋 메시지는 [`.github/ISSUE_TEMPLATE/`](.github/ISSUE_TEMPLATE/),
[`.github/pull_request_template.md`](.github/pull_request_template.md),
[`.gitmessage`](.gitmessage)의 저장소 규약을 따릅니다.

## 라이선스

[MIT License](LICENSE)
