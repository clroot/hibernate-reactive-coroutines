# 사용 가이드

[English](usage-guide.md) | **한국어**

사용하는 프레임워크에 따라 [1장 Spring Boot 설정](#1-spring-boot-설정) 또는
[2장 Ktor 설정](#2-ktor-설정)부터 읽으신 뒤 [3장 리포지토리](#3-리포지토리)로 이어서 보시면 됩니다.
3장부터는 두 환경에 공통이며, 한쪽에만 해당하는 내용은 절 제목에 표시했습니다.

## 목차

- [1. Spring Boot 설정](#1-spring-boot-설정)
- [2. Ktor 설정](#2-ktor-설정)
- [3. 리포지토리](#3-리포지토리)
- [4. 트랜잭션](#4-트랜잭션)
- [5. 연관관계 로딩](#5-연관관계-로딩)
- [6. 블로킹 호출 탐지](#6-블로킹-호출-탐지)
- [7. 관측성 (Spring Boot 전용)](#7-관측성-spring-boot-전용)

## 1. Spring Boot 설정

### 1.1 기본 설정과 관리 클래스 스캔

Spring Boot 메이저 버전에 맞는 스타터를 선택합니다.

- **Spring Boot 3.5.x**: `io.clroot:hibernate-reactive-coroutines-spring-boot-starter`
- **Spring Boot 4.0.x**: `io.clroot:hibernate-reactive-coroutines-spring-boot-starter-boot4`

스타터는 표준 `spring.datasource`와 `spring.jpa` 속성을 읽어 JDBC URL을 Vert.x 형식(`jdbc:` 접두사
제거)으로 변환합니다. 라이브러리 고유 설정은 `spring.jpa.properties.hibernate.reactive` 아래에
둡니다.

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

- **관리 클래스 스캔**: `@SpringBootApplication` 패키지에서 `@Entity`, `@Embeddable`,
  `@MappedSuperclass`, `@Converter`(`AttributeConverter`는 `autoApply`가 동작하도록 별도 등록)를
  자동 스캔합니다.
- **스키마 마이그레이션 순서**: Liquibase, Flyway, Spring SQL 초기화 등 데이터베이스 마이그레이션
  도구는 Hibernate Reactive가 세션 팩토리를 생성하고 스키마를 검증(`ddl-auto: validate`)하기 전에
  자동으로 실행됩니다.
- **방언 설정 생략 가능**: Hibernate가 커넥션 메타데이터에서 방언을 추론할 수 있는 경우
  `spring.jpa.database-platform`을 생략해도 됩니다.
- **JPA 속성 전달**: `hibernate.reactive.*`를 제외한 `spring.jpa.properties.*` 속성은 모두
  Hibernate `Configuration`으로 전달되며 계산된 기본값을 덮어씁니다. IDE 자동 완성을 위해 주요
  Hibernate 속성이 `spring-configuration-metadata.json`에 정의되어 있습니다.

### 1.2 커넥션 풀

| 속성 | 설명 | 기본값 |
| --- | --- | --- |
| `pool-size` | 커넥션 풀 최대 크기 | `10` |
| `connect-timeout` | 커넥션 획득 대기 시간(ms) | Vert.x 기본값 |
| `idle-timeout` | 유휴 커넥션 유지 시간(ms) | Vert.x 기본값 |
| `max-wait-queue-size` | 커넥션 대기 큐 최대 크기 | Vert.x 기본값 |

운영 환경에서는 `connect-timeout`과 `max-wait-queue-size`를 함께 설정하세요. 둘 다 비워 두면
대기 큐가 무제한이 되어 DB 응답이 느려질 때 요청이 즉시 실패하지 않고 쌓여 애플리케이션 전체가
멈출 수 있습니다.

### 1.3 Vert.x 인스턴스

스타터는 Vert.x 인스턴스를 생성해 `Vertx` 빈으로 노출합니다. 애플리케이션이 직접 `Vertx` 빈을
정의하면 그 빈을 재사용해 앱 전체가 하나의 Vert.x를 공유합니다.

아래 설정은 `spring.jpa.properties.hibernate.reactive.vertx` 아래에 두며 스타터가 인스턴스를
생성할 때만 적용됩니다.

| 속성 | 설명 | 기본값 |
| --- | --- | --- |
| `event-loop-pool-size` | 이벤트 루프 스레드 수 | CPU 코어 수 × 2 |
| `max-event-loop-execute-time` | blocked-thread checker 경고 기준 루프 점유 시간 | `2s` |
| `blocked-thread-check-interval` | blocked-thread checker 검사 주기 | `1s` |
| `warning-exception-time` | 경고에 스택트레이스를 포함하는 루프 점유 시간 | `5s` |

시간 값은 Spring duration 문법(`500ms`, `2s`)을 사용합니다. 트랜잭션 블록이 이 이벤트 루프에서
실행되므로, 운영 환경에서는 시간 임계값을 낮춰 블로킹 호출과 위치를 로그에서 즉시 포착하는 것이
좋습니다.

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

### 1.4 이벤트 루프 공유

WebFlux 환경에서는 기본적으로 reactor-netty와 Vert.x가 각자의 이벤트 루프 풀을 생성합니다.
`share-event-loops: true`를 설정하면 내장 Netty 서버가 Vert.x 이벤트 루프 위에서 동작해 HTTP
처리와 DB I/O가 하나의 스레드 풀을 공유합니다.

```yaml
spring:
  jpa:
    properties:
      hibernate:
        reactive:
          vertx:
            share-event-loops: true
```

요청이 처음부터 Vert.x 스레드에서 시작되므로 트랜잭션 진입 시 스레드 전환이 없어지고,
blocked-thread checker, 기본 내장 런타임 블로킹 가드, BlockHound([6장](#6-블로킹-호출-탐지))가
웹 계층까지 함께 감시합니다. 또한 스타터가 `VertxThreadFactory` SPI로 Vert.x 이벤트 루프 스레드에
Reactor `NonBlocking` 마커를 부여하므로, 루프를 공유해도 WebFlux의 `Mono.block()` 차단이 그대로
유지됩니다. 애플리케이션이 직접 `ReactorResourceFactory` 빈을 정의한 경우 그 빈이 우선합니다.

> [!WARNING]
> 풀을 분리하면 트랜잭션 내부의 블로킹 호출이 DB 계층만 멈추지만, 루프를 공유하면 같은 실수가
> 해당 루프의 모든 HTTP 커넥션(헬스체크 포함)을 함께 멈춥니다. 활성화하기 전에 테스트에서
> BlockHound로 블로킹 호출이 없음을 검증하고, 운영 환경의 blocked-thread checker 임계값을
> 낮추세요.

### 1.5 SSL

| `ssl-mode` | 동작 |
| --- | --- |
| `disable` | SSL 미사용 (기본값) |
| `allow` | 서버가 요구할 때만 SSL 사용 |
| `prefer` | SSL을 먼저 시도하고 실패 시 평문 연결 |
| `require` | SSL 필수, JVM 기본 trust store로 인증서 검증 |
| `verify-ca` | SSL 필수, `trust-certificate`의 PEM CA 인증서로 검증 |
| `verify-full` | `verify-ca`에 더해 호스트명(HTTPS) 검증 |

`verify-ca`와 `verify-full`은 PEM 형식 CA 인증서 경로인 `trust-certificate`가 필수입니다. TLS
설정에 오류가 있으면 평문으로 폴백하지 않고 애플리케이션 기동을 중단합니다.

`disable`이 아닌 `spring.jpa.properties.hibernate.reactive.ssl-mode` 값은 JDBC URL의 `sslmode`
파라미터보다 우선합니다. PostgreSQL JDBC URL의 `sslmode`와 `currentSchema` 파라미터는
Hibernate 설정으로 옮겨진 뒤 Vert.x URL에서 제거되며, 나머지 쿼리 파라미터는 그대로 전달됩니다.

### 1.6 리포지토리 스캔

스타터는 `@SpringBootApplication` 패키지 아래에서 Spring Data `CoroutineCrudRepository`를
상속한 인터페이스를 찾아 빈으로 등록합니다. `@Repository`는 붙이지 않아도 됩니다.

```kotlin
// 기본: @SpringBootApplication 패키지를 기준으로 스캔
@SpringBootApplication
class MyApplication

// 다른 패키지 지정
@SpringBootApplication
@EnableHibernateReactiveRepositories(basePackages = ["com.example.repository"])
class MyApplication
```

## 2. Ktor 설정

`io.clroot:hibernate-reactive-coroutines-ktor`와 사용할 DB의 Vert.x SQL 클라이언트를 추가합니다.
Ktor 3.5를 지원하며 Spring 런타임 의존성이 전혀 없습니다.

```kotlin
dependencies {
    implementation("io.clroot:hibernate-reactive-coroutines-ktor:2.1.0")
    runtimeOnly("io.vertx:vertx-pg-client:5.1.10")
    // PostgreSQL SCRAM 인증 사용 시 함께 추가:
    runtimeOnly("com.ongres.scram:scram-client:3.4")
}
```

### 2.1 플러그인 설치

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

| `database {}` 항목 | 설명 | 기본값 |
| --- | --- | --- |
| `url` | 리액티브(`postgresql://host:port/db`) 또는 JDBC(`jdbc:...`) URL (`jdbc:` 접두사 자동 제거) | 없음 |
| `username`, `password` | DB 접속 계정 | 없음 |
| `schemaGeneration` | `hibernate.hbm2ddl.auto` 값 | `"none"` |
| `poolSize` | 커넥션 풀 최대 크기 (0보다 커야 함) | `10` |
| `showSql` | 실행 SQL 로그 출력 여부 | `false` |
| `property(name, value)` | 그 밖의 Hibernate 설정 | |

`repository<R, T, ID>()`(또는 `repository(R::class, T::class, ID::class)`)로 리포지토리를
등록하면 엔티티 `T`도 자동으로 등록됩니다. 리포지토리가 없는 엔티티만 `entity<T>()`나
`entities(A::class, B::class)`로 등록하세요. 플러그인은 클래스패스를 스캔하지 않습니다.

리소스는 `Application` 확장 프로퍼티로 가져옵니다.

| 접근자 | 반환 타입 |
| --- | --- |
| `hibernateRepository<R>()` | 등록된 리포지토리 프록시 |
| `hibernateTransactionExecutor` | `ReactiveTransactionExecutor` |
| `hibernateSessionProvider` | `ReactiveSessionProvider` |
| `hibernateSessionFactory` | `Mutiny.SessionFactory` |
| `hibernateReactive` | 위 리소스를 묶은 `HibernateReactiveResources` |

플러그인은 HTTP 요청을 트랜잭션으로 감싸지 않습니다. 트랜잭션 밖에서 호출한 리포지토리 메서드는
자체 세션을 열고 닫으므로, 여러 작업을 묶으려면 [4.1절](#41-reactivetransactionexecutor)의
`transactional {}`이나 `readOnly {}`를 사용하세요.

### 2.2 Ktor DI 연동

`io.ktor:ktor-server-di`를 추가하고 `dependencyInjection = true`를 설정하면 등록된 리포지토리,
`ReactiveTransactionExecutor`, `ReactiveSessionProvider`, `Vertx`, `HibernateReactiveResources`가
Ktor DI 컨테이너에 등록됩니다.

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

`Mutiny.SessionFactory`는 DI에 단독으로 등록되지 않으며 `HibernateReactiveResources.sessionFactory`를
통해 접근합니다. 이는 Ktor DI의 `AutoCloseable` 자동 종료가 아래의 외부 리소스 소유권 규칙을
우회하지 않도록 하기 위함입니다.

### 2.3 외부 리소스와 소유권

애플리케이션이 이미 `Vertx`나 `Mutiny.SessionFactory`를 관리하고 있다면 `database {}` 대신 해당
인스턴스를 전달합니다.

```kotlin
install(HibernateReactive) {
    vertx = applicationVertx
    sessionFactory = applicationSessionFactory
    closeExternalVertx = false          // 기본값
    closeExternalSessionFactory = false // 기본값

    repository<UserRepository, User, Long>()
}
```

- 플러그인이 생성한 리소스는 `ApplicationStopping` 시점에 세션 팩토리 → Vert.x 순으로 닫힙니다.
- 외부에서 전달한 리소스는 `closeExternalSessionFactory = true` 또는 `closeExternalVertx = true`를
  설정한 경우에만 닫습니다.
- `sessionFactory`만 넘기면 Hibernate Reactive `Implementor` SPI를 통해 Vert.x를 자동 탐색합니다.
  `vertx`도 함께 지정했다면 동일한 인스턴스여야 하며, 다르면 기동에 실패합니다.
- `Implementor` SPI로 Vert.x를 노출하지 않는 커스텀 세션 팩토리는 `vertx`를 명시적으로 지정해야
  합니다.

## 3. 리포지토리

### 3.1 Spring Boot vs Ktor

| 항목 | Spring Boot | Ktor |
| --- | --- | --- |
| 기본 인터페이스 | `org.springframework.data.repository.kotlin.CoroutineCrudRepository` | `io.clroot.hibernate.reactive.repository.CoroutineCrudRepository` |
| 쿼리 어노테이션 | `io.clroot.hibernate.reactive.repository.query.{Query, Param, Modifying}` | 같음 |
| 페이징·정렬 타입 | Spring Data `Pageable`, `Page`, `Slice`, `Sort` | Jakarta Data `PageRequest`, `Page`, `Sort`, `Order` |
| 등록 방식 | 클래스패스 스캔 | `repository<R, T, ID>()` |
| 신규 엔티티 판별 | `Persistable` 우선, 없으면 공통 규칙 | 공통 규칙(`@Version` → ID 값) |
| 생성·수정 시각 | `@CreatedDate`, `@LastModifiedDate` + `AuditingEntityListener` | Hibernate `@CreationTimestamp`, `@UpdateTimestamp` |
| 생성·수정 사용자 | `ReactiveAuditorAware` + Spring Data 어노테이션 | `ReactiveAuditorAware` + 라이브러리 `@CreatedBy`, `@LastModifiedBy` |

Ktor용 기본 인터페이스는 Jakarta Data `DataRepository`를 확장한 코루틴 계약입니다. 완전한
Jakarta Data 프로바이더는 아니므로 lifecycle 어노테이션, `@Find`, `Limit`, `CursoredPage`,
동기식 인터페이스는 지원하지 않습니다.

### 3.2 기본 CRUD

| 메서드 | 반환 타입 | 비고 |
| --- | --- | --- |
| `save(entity)` | `T` | 신규 엔티티는 인자 그대로 persist, 기존 엔티티는 merge |
| `saveAll(entities)` | `Flow<T>` | `Iterable<T>` 또는 `Flow<T>`(Spring) 입력 |
| `findById(id)` | `T?` | 없으면 `null` |
| `findAll()` | `Flow<T>` | Ktor는 `PageRequest`/`Sort`/`Order` 오버로드(`Page<T>`, `List<T>`)도 제공 |
| `findAllById(ids)` | `Flow<T>` | `Iterable<ID>` 또는 `Flow<ID>` 입력 |
| `count()` | `Long` | |
| `existsById(id)` | `Boolean` | |
| `deleteById(id)`, `delete(entity)`, `deleteAllById(ids)`, `deleteAll()`, `deleteAll(entities)` | `Unit` | |

- **신규 엔티티 판별**: `@Version` 필드가 `null`이거나, `@Version`이 없을 때 `@Id`가 `null` 또는
  원시 타입 기본값(0)이면 신규로 간주합니다. 따라서 `@Version` 없는 할당형 ID는 항상 merge되며,
  Spring Boot에서는 `Persistable`을 구현해 제어할 수 있습니다.
- **`save` 동작**: 신규 엔티티는 전달한 인스턴스에 생성된 ID가 채워지지만, 기존 엔티티는 merge된
  인스턴스가 반환되므로 이후에도 반환값을 계속 사용하세요.
- **삭제는 조회 후 제거**: cascade와 `@PreRemove` 콜백을 보장하기 위해 `SELECT`가 한 번 더
  실행됩니다. 대량 삭제는 `@Modifying @Query("DELETE ...")`를 사용하세요.
- **`Flow`는 스트리밍이 아닙니다**: 전체 결과를 메모리에 적재한 뒤 방출합니다. 큰 테이블은
  페이지네이션을 사용하세요.
- **`@JvmInline` value class**를 ID 타입으로 사용할 수 있습니다.

### 3.3 파생 쿼리

메서드 이름을 기동 시점에 HQL로 파싱하고 JPA 엔티티 프로퍼티와 대조해 검증합니다.

```kotlin
interface UserRepository : CoroutineCrudRepository<User, Long> {
    suspend fun findByEmail(email: String): User?
    suspend fun findByNameAndStatus(name: String, status: Status): User?
    suspend fun findAllByStatus(status: Status): List<User>
    suspend fun findAllByNameContaining(name: String): List<User>
    suspend fun findTop5ByStatusOrderByCreatedAtDesc(status: Status): List<User>
    suspend fun existsByEmail(email: String): Boolean
    suspend fun countByStatus(status: Status): Long
    suspend fun deleteByEmail(email: String): Int   // Unit, Int, Long 중 선택
}
```

지원 접두사: `find`, `read`, `get`, `query`, `search`, `stream`, `count`, `exists`, `delete`,
`remove`, 그리고 `Distinct`, `First[N]`, `Top[N]`, `AllIgnoreCase`.

| 키워드 | 예시 | 조건 |
| --- | --- | --- |
| `And` / `Or` | `findByNameAndEmail`, `findByNameOrEmail` | `name = ? AND email = ?` / `OR` |
| `Is` / `Equals` / `Not` / `IsNot` | `findByStatusNot` | `status <> ?` |
| `Between` | `findByAgeBetween` | `age BETWEEN ? AND ?` |
| `LessThan` / `LessThanEqual` / `GreaterThan` / `GreaterThanEqual` | `findByAgeLessThan` | `<` / `<=` / `>` / `>=` |
| `Before` / `After` | `findByCreatedAtBefore` | `<` / `>` |
| `Like` / `NotLike` | `findByNameLike` | `name LIKE ?` (패턴 이스케이프 없음) |
| `Containing` / `NotContaining` | `findByNameContaining` | `name LIKE %?%` (`%`, `_`, `\` 이스케이프) |
| `StartingWith` / `EndingWith` | `findByNameStartingWith` | `name LIKE ?%` / `%?` (`%`, `_`, `\` 이스케이프) |
| `In` / `NotIn` | `findByStatusIn` | `status IN (?)` / `NOT IN` |
| `IsNull` / `IsNotNull` | `findByDeletedAtIsNull` | `deletedAt IS NULL` / `IS NOT NULL` |
| `IsEmpty` / `IsNotEmpty` | `findByRolesIsEmpty` | `roles IS EMPTY` / `IS NOT EMPTY` |
| `True` / `False` | `findByActiveTrue` | `active = TRUE` / `FALSE` |
| `IgnoreCase` / `AllIgnoreCase` | `findByEmailIgnoreCase` | `LOWER(email) = LOWER(?)` (`String` 전용) |
| `OrderBy` (`Asc` / `Desc`) | `findByStatusOrderByNameAsc` | `ORDER BY name ASC` |

- `findByAddressCity` 또는 `findByAddress_City` 같은 중첩 경로도 엔티티 계층에서 해석됩니다.
- 엔티티 이름은 JPA 메타모델에서 가져오므로 `@Entity(name = "...")`도 그대로 반영됩니다.
- 존재하지 않는 프로퍼티, 미지원 키워드(`Near`, `Within`, `Regex`, `Exists`), 비-`String`
  프로퍼티의 `IgnoreCase`, 이름·인자 수가 같은 오버로드, `suspend`가 아닌 쿼리 메서드는 기동
  시점에 거부됩니다.

### 3.4 @Query

Spring Boot와 Ktor 모두 이 라이브러리의 쿼리 어노테이션을 사용합니다.

```kotlin
import io.clroot.hibernate.reactive.repository.query.Modifying
import io.clroot.hibernate.reactive.repository.query.Param
import io.clroot.hibernate.reactive.repository.query.Query
```

```kotlin
interface UserRepository : CoroutineCrudRepository<User, Long> {
    // 이름 파라미터는 Kotlin 파라미터 이름과 자동 매칭됩니다 (-java-parameters 필요).
    @Query("SELECT u FROM User u WHERE u.status = :status AND u.role = :role")
    suspend fun findByStatusAndRole(status: Status, role: Role): List<User>

    // 다른 이름으로 바인딩하려면 @Param을 사용합니다.
    @Query("FROM User u WHERE u.status = :s")
    suspend fun findByStatus(@Param("s") status: Status): List<User>

    // 위치 파라미터는 ?1부터 연속이어야 합니다.
    @Query("SELECT u FROM User u WHERE u.age BETWEEN ?1 AND ?2")
    suspend fun findByAgeBetween(minAge: Int, maxAge: Int): List<User>

    // Native SQL은 읽기 전용입니다.
    @Query("SELECT * FROM users WHERE status = :status", nativeQuery = true)
    suspend fun findNative(status: String): List<User>
}
```

- 이름 파라미터(`:name`)와 위치 파라미터(`?1`)는 섞을 수 없으며, 번호 없는 `?`는 지원하지
  않습니다.
- PostgreSQL 달러 인용 리터럴(`$$...$$`)과 SQL 주석(`--`, 중첩 `/* ... */`)은 Hibernate HQL
  파서와 Native 파서의 처리 차이 때문에 거부됩니다.
- JPQL에서는 전달된 `Sort`(또는 정렬을 포함한 `Pageable`/`PageRequest`)가 기존 `ORDER BY` 뒤에
  덧붙습니다. Native 쿼리는 동적 정렬 파라미터를 받을 수 없습니다.

#### 프로젝션

스칼라, 집계, HQL 생성자 표현식(`SELECT new ...`)을 지원합니다. 인터페이스 프로젝션, `Tuple`,
배열 반환은 지원하지 않습니다.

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

JPQL `UPDATE`·`DELETE`에는 `@Modifying`을 붙입니다. 반환 타입은 `Int`, `Long`, `Unit` 중
하나이며 Native SQL(`nativeQuery = true`)은 사용할 수 없습니다.

```kotlin
@Modifying
@Query("UPDATE User u SET u.status = :newStatus WHERE u.status = :oldStatus")
suspend fun updateStatus(oldStatus: Status, newStatus: Status): Int
```

벌크 업데이트는 이미 세션에 올라온 엔티티를 갱신하지 않습니다. 같은 트랜잭션의 후속 조회가 DB의
최신 값을 보아야 한다면 `@Modifying(clearAutomatically = true)`로 세션을 비우세요.

### 3.6 페이지네이션과 정렬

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

| 반환 타입 | `COUNT` 쿼리 동작 |
| --- | --- |
| Spring `Page<T>` | 카운트 쿼리 실행 |
| Spring `Slice<T>` | 카운트 쿼리 생략 (`pageSize + 1`건 조회) |
| Jakarta Data `Page<T>` | `PageRequest.withoutTotal()`이면 카운트 쿼리 생략 (`totalElements()` 호출 시 예외) |

Jakarta Data는 offset 기반만 지원하며 `CursoredPage`는 구현되어 있지 않습니다. `Top`/`First`와
`Pageable`/`PageRequest`는 함께 사용할 수 없습니다.

#### COUNT 쿼리 자동 생성

`Page`를 반환하는 `@Query`는 단순 엔티티 쿼리(`SELECT u FROM User u ...` 또는 `FROM User u ...`)일
때만 COUNT 쿼리를 자동 생성합니다. 아래에 해당하면 `countQuery`를 직접 작성해야 합니다.

- 프로젝션, 조인(`JOIN FETCH` 및 암묵적 경로 조인 포함), `GROUP BY`, `HAVING`, 집합 연산
  (`UNION`/`INTERSECT`/`EXCEPT`), 후행 `SELECT`
- 쿼리 내 `LIMIT`/`OFFSET`/`FETCH` 또는 파라미터가 포함된 `ORDER BY`
- 함수나 다단계 경로 탐색이 포함된 정렬식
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

`@CreatedDate`와 `@LastModifiedDate`는 `AuditingEntityListener`가 채웁니다.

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

`@CreatedBy`와 `@LastModifiedBy`를 사용하려면 `ReactiveAuditorAware` 빈을 하나 등록합니다.
WebFlux에서는 ThreadLocal `SecurityContextHolder`가 비어 있으므로 `ReactiveSecurityContextHolder`를
읽어야 합니다.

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

Ktor에서는 시각 필드에 Hibernate `@CreationTimestamp` / `@UpdateTimestamp`를 사용하고(별도
리스너나 플러그인 설정 불필요), 사용자 필드에 라이브러리 `@CreatedBy` / `@LastModifiedBy`를
사용합니다.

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

`getCurrentAuditor()`가 `null`을 반환하면 사용자 필드는 변경되지 않습니다. 벌크 `@Modifying`
쿼리와 Native SQL은 엔티티 생명주기를 거치지 않으므로 Auditing이 적용되지 않습니다.

### 3.8 @Lock

Spring Boot와 Ktor 모두에서 파생 `find...` 쿼리 또는 HQL `@Query` 메서드에 `@Lock(LockModeType)`을
붙여 비관적 락·낙관적 락을 적용할 수 있습니다.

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

- 쓰기 계열 락(`PESSIMISTIC_WRITE`, `PESSIMISTIC_FORCE_INCREMENT`, `OPTIMISTIC_FORCE_INCREMENT`,
  `WRITE`)은 쓰기 세션을 통해 실행되므로 읽기 전용 트랜잭션 안에서는
  `ReadOnlyTransactionException`이 발생합니다. 읽기·낙관적 락(`PESSIMISTIC_READ`, `OPTIMISTIC`,
  `READ`, `NONE`)은 읽기 전용 트랜잭션에서도 실행할 수 있습니다.
- `Page` 쿼리와 함께 쓰면 본문 조회 쿼리에만 락이 적용되며 `COUNT` 쿼리에는 적용되지 않으므로
  PostgreSQL 등에서 `COUNT(*)`와 `FOR UPDATE` 충돌이 나지 않습니다.
- `@Modifying`, `nativeQuery = true`, 또는 `find`가 아닌 파생 쿼리(`exists`, `count`, `delete`)에
  `@Lock`을 붙이면 기동 시점에 거부됩니다.

## 4. 트랜잭션

### 4.1 ReactiveTransactionExecutor

Spring Boot와 Ktor 모두에서 사용할 수 있는 프로그래밍 방식 트랜잭션 API입니다. Spring에서는
빈으로 주입받고, Ktor에서는 `hibernateTransactionExecutor`를 사용합니다.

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

- **`transactional {}`**: 쓰기 트랜잭션을 엽니다(기본 타임아웃 `30s`). 예외 시 롤백, 정상 완료 시
  flush 후 커밋합니다. 이미 활성 트랜잭션이 있으면(`AmbientTransactionProbe`를 통해 Spring
  `@Transactional` 포함) 기존 세션에 참여합니다.
- **`readOnly {}`**: `FlushMode.MANUAL`이 적용된 읽기 전용 세션을 열어 dirty checking 쓰기를 막고,
  쓰기 연산 시도 시 `ReadOnlyTransactionException`을 던집니다.
- **중첩 타임아웃**: 중첩 블록은 `minOf(자신 타임아웃, 부모 남은 시간)`을 적용합니다.
- **코루틴 컨텍스트**: 세션을 소유한 Vert.x 이벤트 루프에서 실행되면서 호출자의 코루틴 컨텍스트
  (MDC, 트레이싱, Reactor context)를 그대로 유지합니다.

트랜잭션 블록 안에서 별도 스코프로 코루틴을 분리(`launch`/`async`)하거나 디스패처를 바꾸거나
블로킹 I/O를 실행하지 마세요. 테스트에서는 BlockHound([6장](#6-블로킹-호출-탐지))로 탐지할 수
있습니다.

### 4.2 @Transactional (Spring Boot 전용)

Spring Boot 3.5와 4.0 모두 별도 설정 없이 `suspend` 함수에서 `@Transactional`을 지원합니다.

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
        // 예외가 발생하면 두 변경이 모두 롤백됩니다.
    }
}
```

`@Transactional` 안에서 `tx.transactional {}`을 호출하면 기존 Spring 트랜잭션에 참여합니다.
`readOnly = true` 트랜잭션 안에서 쓰기 트랜잭션을 시작하면 `ReadOnlyTransactionException`이
발생합니다.

중첩 `Propagation.REQUIRES_NEW`는 지원하지 않습니다. 부모가 커넥션을 점유한 채 자식이 두 번째
커넥션을 요구하므로 풀이 고갈될 수 있습니다. 런타임이 중첩 사용을 막지는 않으므로, 커밋 후
후속 작업이 필요할 때는 트랜잭션 이벤트([4.5절](#45-트랜잭션-이벤트-spring-boot-전용))를
사용하세요.

### 4.3 트랜잭션 격리 수준 (Spring Boot 전용)

`@Transactional(isolation = ...)`은 트랜잭션 시작 시 리액티브 커넥션에 적용됩니다.

- **PostgreSQL**: 트랜잭션을 시작한 뒤 `SET TRANSACTION ISOLATION LEVEL ...`을 실행합니다
  (현재 트랜잭션에만 적용).
- **MySQL / MariaDB**: 현재 세션 격리 수준을 읽어 둔 뒤 다음 트랜잭션에
  `SET TRANSACTION ISOLATION LEVEL ...`을 적용하고 트랜잭션을 시작합니다(시작 실패 시 세션 격리
  수준 복원).
- **그 밖의 DB**: 기본 격리 수준 외의 값을 지정하면 `InvalidIsolationLevelException`으로 즉시
  실패합니다.

### 4.4 트랜잭션 타임아웃 (Spring Boot 전용)

`@Transactional(timeout = ...)`은 트랜잭션 데드라인을 설정합니다.

- **PostgreSQL**: 리포지토리 호출과 커밋 전후 데드라인 검사에 더해, 매 리포지토리 작업과 flush
  직전에 남은 시간으로 `SET LOCAL statement_timeout`을 갱신합니다. 데드라인을 넘긴 쿼리는 DB
  서버 측에서 중단되며 `SET LOCAL`은 트랜잭션 종료 시 해제됩니다.
- **그 밖의 DB**: Hibernate Reactive가 이식 가능한 쿼리 취소 API를 제공하지 않으므로
  애플리케이션 계층의 데드라인 검사만 동작하며 이미 실행 중인 SQL은 완료될 때까지 기다립니다.

### 4.5 트랜잭션 이벤트 (Spring Boot 전용)

`@TransactionalEventListener`를 사용하려면 일반 `ApplicationEventPublisher` 대신 스타터가
등록하는 리액티브 `TransactionalEventPublisher` 빈으로 발행해야 합니다.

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
        // 커밋에 성공한 뒤에만 실행됩니다.
    }
}
```

`publishEvent`가 반환하는 `Mono`를 반드시 `awaitSingleOrNull()` 등으로 대기해야 트랜잭션
동기화 콜백이 등록됩니다.

## 5. 연관관계 로딩

Hibernate Reactive는 동기 Lazy Loading을 지원하지 않습니다. 초기화되지 않은 연관관계에 접근하면
컬렉션은 `HR000056`, 엔티티는 `HR000037` 예외가 발생합니다. 아래 두 가지 방법 중 하나로
명시적으로 로딩하세요.

### 5.1 FETCH JOIN (권장)

```kotlin
interface ParentRepository : CoroutineCrudRepository<Parent, Long> {
    @Query("SELECT p FROM Parent p LEFT JOIN FETCH p.children WHERE p.id = :id")
    suspend fun findByIdWithChildren(id: Long): Parent?
}
```

### 5.2 fetch() (Spring Boot 전용)

이미 조회한 엔티티의 지연 연관관계는 활성 트랜잭션 안에서 `TransactionalAwareSessionProvider`로
불러옵니다.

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

| 메서드 | 용도 |
| --- | --- |
| `fetch(entity, Entity::property)` | 영속 상태 엔티티의 연관관계 하나를 불러오고 반환 |
| `fetchAll(entity, vararg properties)` | 여러 연관관계를 순차적으로 로딩 |
| `fetchFromDetached(entity, Entity::class, Entity::property)` | 준영속 엔티티를 merge한 뒤 연관관계 하나를 로딩 |

## 6. 블로킹 호출 탐지

트랜잭션 블록은 Vert.x 이벤트 루프에서 실행되므로, 블로킹 호출 하나가 같은 루프를 공유하는 모든
작업을 멈춥니다. 이 라이브러리는 운영 환경에서도 오버헤드 없이 즉시 예외를 던지는 기본 런타임
가드와, 테스트 환경에서 일반 JVM 블로킹까지 잡는 BlockHound 통합을 함께 제공합니다.

### 6.1 기본 내장 런타임 가드 (운영 환경 적용)

BlockHound 없이도 이벤트 루프에서 리액티브 블로킹 연산자를 호출하면 즉시 `IllegalStateException`이
발생합니다.

- **Mutiny (`core`, Ktor, Spring Boot)**: `ReactiveTransactionExecutor`와 `ReactiveSessionProvider`가
  Mutiny `Infrastructure`에 호출 스레드 검사를 등록해 Vert.x 이벤트 루프에서
  `Uni.await().indefinitely()`, `Uni.await().atMost(...)`, `Multi.subscribe().asIterable()` /
  `asStream()`을 호출하면 `IllegalStateException`을 던집니다. Spring Boot에서는 Reactor
  `NonBlocking` 스레드까지 함께 차단합니다.
- **Reactor (`spring-boot-starter`, `-boot4`)**: Vert.x `VertxServiceProvider` SPI로 등록되는
  `ReactorNonBlockingVertxThreadFactory`가 비-워커 Vert.x 이벤트 루프 스레드에 Reactor
  `NonBlocking` 마커 인터페이스를 구현합니다. `transactional {}`, `@Transactional`의 리액티브 세션
  콜백, `share-event-loops: true` 환경의 WebFlux 핸들러 등 Vert.x 이벤트 루프 스레드에서
  `Mono.block()`, `Flux.blockFirst()`, `blockLast()`, `toIterable()`, `toStream()`을 호출하면 즉시
  `IllegalStateException`이 발생합니다(`Mono.just(...).block()`, `Mono.fromCallable(...).block()` 같은
  동기 단축 경로는 Reactor 자체가 블로킹 구독자를 거치지 않고 바로 값을 반환합니다).

Vert.x 워커 스레드(`isWorker == true`)와 일반 스레드는 제한하지 않습니다. `Thread.sleep`,
`runBlocking {}`, JDBC, 동기 HTTP·파일 I/O 같은 일반 JVM 블로킹 호출은 프레임워크 훅으로 잡을 수
없으므로 테스트에서는 BlockHound를, 운영 환경에서는 Vert.x blocked-thread checker를 함께
사용하세요.

### 6.2 BlockHound 설정 (테스트·개발 환경)

`hibernate-reactive-coroutines-blockhound` 모듈은 `ServiceLoader`를 통해 Vert.x 이벤트 루프
스레드(`VertxThread`)를 [BlockHound](https://github.com/reactor/BlockHound) 감시 대상에
등록합니다(Reactor 기본 통합은 reactor-netty 스레드만 감시합니다).

```kotlin
dependencies {
    testImplementation("io.clroot:hibernate-reactive-coroutines-blockhound:2.1.0")
}

tasks.withType<Test> {
    // JDK 13 이상에서 BlockHound 바이트코드 계측에 필요합니다.
    jvmArgs(
        "-XX:+AllowRedefinitionToAddDeleteMethods",
        "-Djdk.attach.allowAttachSelf=true",
    )
}
```

### 6.3 BlockHound 사용법

테스트 시작 시 `BlockHound.install()`을 한 번 호출하면 이벤트 루프 내 블로킹 호출 시
`BlockingOperationError`가 발생합니다.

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

BlockHound는 테스트와 개발 환경에서만 사용하고, 운영 환경에서는
[1.3절](#13-vertx-인스턴스)의 Vert.x blocked-thread checker를 활용하세요.

## 7. 관측성 (Spring Boot 전용)

### 7.1 Micrometer 관측 및 메트릭

클래스패스에 `io.micrometer:micrometer-core`(예: `spring-boot-starter-actuator`)와
`ObservationRegistry` 빈이 있으면, Spring Boot 스타터가 트랜잭션·세션·리포지토리 쿼리에 대한
Micrometer `Observation` 계측과 메트릭을 자동으로 등록합니다. `micrometer-core`는 선택적
의존성이므로 사용하지 않는 애플리케이션에는 런타임 부하가 없습니다.

계측을 비활성화하려면 다음 속성을 설정합니다.

```yaml
spring:
  jpa:
    properties:
      hibernate:
        reactive:
          observability:
            enabled: false
```

| 이름 | 종류 | 설명 | 주요 태그 |
| --- | --- | --- | --- |
| `hibernate.reactive.transaction.begin` | Observation / Timer | `HibernateReactiveTransactionManager`의 트랜잭션 시작 단계 | `read_only`, `outcome` (`success`, `error`, `cancelled`) |
| `hibernate.reactive.transaction.commit` | Observation / Timer | 트랜잭션 flush 및 커밋 단계 | `outcome` (`committed`, `rolled_back`, `error`, `cancelled`), `rollback_cause`, `timed_out` |
| `hibernate.reactive.transaction.rollback` | Observation / Timer | 트랜잭션 롤백 단계 | `outcome` (`rolled_back`, `error`, `cancelled`), `rollback_cause` (`timeout`, `rollback_only`, `application_error`), `timed_out` |
| `hibernate.reactive.session.execution` | Observation / Timer | `ReactiveTransactionExecutor` (`transactional {}` / `readOnly {}`) 실행 | `mode` (`read_write`, `read_only`), `joined` (`true`, `false`), `outcome` (`success`, `timeout`, `error`) |
| `hibernate.reactive.repository.query` | Observation / Timer | `suspend` 리포지토리 메서드 실행 | `repository`, `method`, `kind` (`crud`, `derived`, `annotated`, `pagination`), `outcome` (`success`, `error`) |
| `hibernate.reactive.sessions.open` | Gauge | 현재 열려 있는 `Mutiny.Session` 수 (`MeterRegistry`가 있을 때 등록) | — |
| `hibernate.reactive.transaction.timeouts` | Counter | 타임아웃이 발생한 Hibernate Reactive 트랜잭션 수 (`MeterRegistry`가 있을 때 등록) | — |

### 7.2 헬스 인디케이터

클래스패스에 Spring Boot Actuator(`spring-boot-starter-actuator`)가 있으면 스타터가
`Mutiny.SessionFactory`에 대한 `hibernateReactiveHealthIndicator`(`ReactiveHealthIndicator`)를
자동으로 등록합니다. 검증 쿼리를 논블로킹으로 실행해 DB 연결 상태를 확인하며, `database`
(Hibernate `JdbcServices` 방언에서 확인 가능한 경우)와 `validationQuery` 세부 정보를 제공합니다.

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

헬스 인디케이터를 끄려면 `management.health.hibernateReactive.enabled=false`를 설정하고, 직접
구현으로 대체하려면 `hibernateReactiveHealthIndicator` 빈을 등록하세요.
