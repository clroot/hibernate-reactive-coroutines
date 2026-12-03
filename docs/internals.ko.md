# 내부 동작

[English](internals.md) | **한국어**

세션과 트랜잭션이 코루틴을 따라 전파되는 방식과, 리포지토리 프록시가 메서드 호출을 쿼리 실행으로
바꾸는 구조를 설명합니다. 사용자 API와 설정 방법은 [사용 가이드](usage-guide.ko.md)를 참고하세요.

## 1. 모듈 구성

```mermaid
flowchart TB
    subgraph Integrations["통합 계층"]
        Boot3["spring-boot-starter<br/>(Boot 3.5)"]
        Boot4["spring-boot-starter-boot4<br/>(Boot 4.0)"]
        Ktor["ktor<br/>(Ktor 3.5)"]
    end

    subgraph Shared["공통 계층"]
        Repository["repository<br/>프록시 런타임 · 쿼리 파서 · Jakarta Data 계약"]
        Core["core<br/>세션 컨텍스트 · 트랜잭션 실행기 · 세션 제공자"]
    end

    BlockHound["blockhound<br/>Vert.x 이벤트 루프 BlockHound 통합"]

    Boot3 --> Repository
    Boot4 --> Repository
    Ktor --> Repository
    Repository --> Core
    Core --> HR["Hibernate Reactive · Mutiny · Vert.x"]
    BlockHound -.-> HR
```

| 모듈 | 역할 | 주요 의존성 |
| --- | --- | --- |
| `core` | `ReactiveSessionContext`, `ReactiveTransactionExecutor`, `ReactiveSessionProvider`, `AmbientTransactionProbe` | Hibernate Reactive, Mutiny Kotlin, Vert.x, kotlinx.coroutines |
| `repository` | 리포지토리 프록시 런타임, 파생 쿼리 파서·HQL 컴파일러, `@Query`/`@Param`/`@Modifying`, Jakarta Data `CoroutineCrudRepository`, `ReactiveAuditorAware` | `core`, Jakarta Data API |
| `spring-boot-starter`, `-boot4` | 자동 설정, `@Transactional` 관리자, 격리·타임아웃 설정기, Spring Data 어댑터, Auditing, WebFlux 루프 공유 | `repository`, Spring Boot BOM |
| `ktor` | `HibernateReactive` 플러그인, 리소스 소유권 관리, 선택적 `ktor-server-di` 브리지, 사용자 Auditing | `repository`, Ktor Server |
| `blockhound` | `VertxThread` 이벤트 루프를 BlockHound 비블로킹 스레드로 등록 | BlockHound, Vert.x |

두 Spring 스타터는 `hibernate-reactive-coroutines-spring-boot-starter-common/src` 소스 트리를
공유해 각 Boot BOM으로 교차 컴파일합니다(`verifyStarterSourceLayout` 태스크가 단일 소유권을
검증합니다). 버전별 모듈에는 `AutoConfiguration.imports`와 Boot 4 전용
`HibernateReactiveTransactionManagementAutoConfiguration`만 위치하며, Boot 3·4에서 클래스명이
다른 웹 서버 자동 설정 등은 문자열 이름으로 참조합니다.

## 2. 세션과 코루틴 컨텍스트

### 2.1 ReactiveSessionContext

`ReactiveSessionContext`는 `CoroutineContext.Element`로, `withContext(context)` 블록 내부의 모든
중단 지점(suspension point)에 활성 세션을 전달합니다.

| 필드 | 의미 |
| --- | --- |
| `session` | 공유되는 `Mutiny.Session` |
| `mode` | `READ_ONLY` 또는 `READ_WRITE` |
| `timeout` | 블록에 허용된 시간 예산 |
| `startTimeNanos` | 남은 시간 계산을 위한 단조 시각 (`MonotonicClock.nanoTime()`, 기본 `System.nanoTime()`) |

`currentContextOrNull()`과 `currentSessionOrNull()`은 현재 코루틴 컨텍스트에서 세션 정보를
조회하며, 세션 블록 밖에서는 `null`을 반환합니다.

### 2.2 Vert.x 스레드 고정

Hibernate Reactive 세션은 자신을 생성한 Vert.x 이벤트 루프 스레드에 묶여 있으며, 다른 스레드에서
접근하면 `HR000069` 오류가 발생합니다. 따라서 세션을 열거나 사용하는 모든 경로는 스레드 고정을
유지합니다.

- `ReactiveTransactionExecutor`는 `withTransaction`/`withSession` 콜백 안에서
  `Vertx.currentContext()`를 캡처하고 `requireVertxContext().dispatcher()` 위에서 블록을
  실행합니다.
- Spring의 `MutinySessionHolder`는 `doBegin` 시점에 캡처한 Vert.x `Context`를 보관하며,
  `HibernateReactiveTransactionManager`(`runOnVertxContext`)와
  `TransactionalAwareSessionProvider` 모두 해당 컨텍스트의 디스패처로 전환해 실행합니다.

블록 내부에서 디스패처를 바꾸거나 분리된 코루틴을 `launch`하면 스레드 고정이 깨집니다.

또한 `ReactiveTransactionExecutor`, `ReactiveSessionProvider` 및 Spring Boot 통합은
`MutinyBlockingGuard`를 통해 Mutiny의 `canCallerThreadBeBlocked` 검사를 등록하여 Vert.x 이벤트 루프
스레드(Spring Boot에서는 Reactor `NonBlocking` 스레드 포함)에서 Mutiny 블로킹 연산자가 즉시
실패하도록 합니다. Spring Boot 스타터는 `VertxServiceProvider` SPI로
`ReactorNonBlockingVertxThreadFactory`를 등록해 비-워커 `VertxThread`가 Reactor의 `NonBlocking`
마커 인터페이스를 구현하도록 하며, 이를 통해 `Mono.block()` 등의 호출도 즉시 차단합니다.

### 2.3 ReactiveSessionOperations

리포지토리 런타임은 오직 `ReactiveSessionOperations`의 `read`와 `write`를 통해서만 세션을
획득합니다. 두 구현체는 서로 상속 관계가 아니라 각각 `ReactiveSessionOperations`를 독립
구현합니다.

- **`ReactiveSessionProvider`** (`core`, Ktor 및 단독 `core` 사용자용):
  1. 코루틴 컨텍스트에 `ReactiveSessionContext`가 있으면 재사용합니다(`READ_ONLY`에서 `write`
     호출 시 `ReadOnlyTransactionException`).
  2. 없으면 단발성 `withSession`(`read`) 또는 `withTransaction`(`write`)을 엽니다.
- **`TransactionalAwareSessionProvider`** (`spring-boot-starter`, Spring 리포지토리용):
  1. Spring `ReactorContext`의 `TransactionSynchronizationManager`에서 활성
     `MutinySessionHolder`를 찾아 홀더의 Vert.x 디스패처에서 실행하며 타임아웃을 검사합니다.
  2. 없으면 코루틴의 `ReactiveSessionContext`(`ReactiveTransactionExecutor`)를 재사용합니다.
  3. 둘 다 없으면 단독 `withSession`/`withTransaction`을 엽니다.

## 3. 트랜잭션

### 3.1 ReactiveTransactionExecutor

`transactional {}`과 `readOnly {}`는 모두 `executeInSession`으로 모입니다.

```mermaid
flowchart TB
    Start["transactional / readOnly 호출"] --> Parent{"코루틴 컨텍스트에<br/>ReactiveSessionContext 존재?"}
    Parent -- 있음 --> Promote{"읽기 전용 컨텍스트에서<br/>쓰기 요청?"}
    Promote -- 예 --> Reject["ReadOnlyTransactionException"]
    Promote -- 아니오 --> Join["기존 세션 참여<br/>(timeout = min(자신, 부모 남은 시간))"]
    Parent -- 없음 --> Probe{"AmbientTransactionProbe가<br/>외부 트랜잭션 감지?"}
    Probe -- 감지 --> Join
    Probe -- 없음 --> Open["새 세션 열기<br/>withTransaction 또는 withSession"]
    Open --> Dispatch["Vert.x 디스패처로 전환"]
    Dispatch --> Context["ReactiveSessionContext 붙여 블록 실행"]
    Context --> Done["커밋 또는 롤백 후 세션 종료"]
```

`AmbientTransactionProbe`는 `core`가 Spring에 의존하지 않고도 바깥쪽 `@Transactional`을
감지하기 위한 훅입니다(`SpringAmbientTransactionProbe`가 `ReactorContext`를 통해
`TransactionSynchronizationManager`를 조회합니다). 이 훅이 없으면 `@Transactional` 안에서
`tx.transactional {}`을 호출할 때 별도의 세션이 새로 열립니다.

새 세션을 열 때는 `callerContext = currentCoroutineContext().minusKey(Job)`을 Vert.x
디스패처와 결합하므로 MDC, 트레이싱, `ReactorContext`가 블록 내부까지 유지됩니다. `readOnly {}`는
`setDefaultReadOnly(true)`와 `FlushMode.MANUAL`을 설정합니다.

### 3.2 Spring: HibernateReactiveTransactionManager

`@Transactional`은 Spring의 `AbstractReactiveTransactionManager`를 상속한
`HibernateReactiveTransactionManager`가 처리합니다. 트랜잭션 상태는 `MutinySessionHolder`에
담겨 `TransactionSynchronizationManager`에 바인딩되고 Reactor 컨텍스트를 통해 전파됩니다.

| 단계 | 동작 |
| --- | --- |
| `doBegin` | `Mutiny.Session`을 열고 `Vertx.currentContext()`를 캡처해 `MutinySessionHolder`를 생성합니다. `TransactionIsolationConfigurer.begin`과 `TransactionTimeoutConfigurer.configure`를 적용하고 `isDefaultReadOnly`를 설정한 뒤 홀더를 바인딩합니다. |
| 블록 실행 | 리포지토리 호출이 `TransactionalAwareSessionProvider`를 거쳐 홀더의 Vert.x 디스패처에서 실행됩니다. |
| `doCommit` | 타임아웃 외 사유로 `rollbackOnly`가 표시됐으면 롤백 후 `UnexpectedRollbackException`을 던집니다. 아니면 데드라인을 검사하고 `statement_timeout`을 갱신한 뒤 `session.flush()` 후 커밋합니다(타임아웃·flush 실패 시 롤백). |
| `doRollback` | 홀더의 Vert.x 컨텍스트에서 리액티브 커넥션을 롤백합니다. |
| `doCleanupAfterCompletion` | 홀더 바인딩을 해제하고 Vert.x 컨텍스트에서 `Mutiny.Session`을 닫습니다. |

`Propagation.REQUIRES_NEW`를 만나면 `doSuspend`가 부모 홀더를 분리하고 새 세션·커넥션을 엽니다.
부모가 커넥션을 쥔 채 대기하므로 부하 상황에서 커넥션 풀이 고갈될 수 있어 중첩 `REQUIRES_NEW`는
지원하지 않습니다.

### 3.3 격리 수준과 타임아웃

- **격리 수준 (`TransactionIsolationConfigurer`)**: PostgreSQL에서는 `beginTransaction()` 직후
  `SET TRANSACTION ISOLATION LEVEL`을 실행합니다. MySQL/MariaDB에서는 먼저
  `@@SESSION.transaction_isolation`(실패 시 `tx_isolation`)을 읽어 둔 뒤 다음 트랜잭션에
  `SET TRANSACTION ISOLATION LEVEL`을 설정하고 `beginTransaction()`을 실행하며, 실패 시 세션
  격리 수준을 복원합니다. 미지원 DB는 `InvalidIsolationLevelException`을 던집니다.
- **타임아웃 (`TransactionTimeoutConfigurer` + `MutinySessionHolder`)**:
  - *애플리케이션 계층*: `MutinySessionHolder`가 `startTimeNanos`와 `timeout`을 기록하며,
    `TransactionalAwareSessionProvider`와 `doCommit`이 남은 시간이 0이 되면
    `TransactionTimedOutException` / `UnexpectedRollbackException`을 발생시킵니다.
  - *데이터베이스 계층 (PostgreSQL)*: `TransactionTimeoutConfigurer`가 `doBegin`,
    `TransactionalAwareSessionProvider`의 매 리포지토리 작업 직전, `doCommit`의 `session.flush()`
    직전에 `SET LOCAL statement_timeout = <remainingMs>`(올림, 최소 `1` ms)을 실행합니다.
    `SET LOCAL`은 트랜잭션 종료 시 자동으로 해제됩니다.
  - `ReactiveTransactionExecutor`는 프레임워크 중립성을 유지하기 위해 코루틴 `withTimeout`만
    사용합니다.

## 4. 리포지토리 런타임

### 4.1 공유 구조

프록시 디스패치, CRUD, 쿼리 실행, 페이지네이션 로직은 모두 `repository` 모듈에 있습니다.
Spring Boot와 Ktor는 인터페이스 탐색, 쿼리 메타데이터 파싱, 페이징 어댑터, 엔티티 생명주기
훅만 제공합니다.

```mermaid
flowchart LR
    subgraph Spring["Spring Boot"]
        Registrar["HibernateReactiveRepositoryRegistrar<br/>클래스패스 스캔"] --> FactoryBean["HibernateReactiveRepositoryFactoryBean"]
        FactoryBean --> SpringParser["QueryMethodParser"]
        FactoryBean --> SpringAdapter["SpringRepositoryRuntimeAdapter<br/>Pageable · Page · Slice · Sort"]
    end

    subgraph KtorSide["Ktor"]
        Plugin["HibernateReactive 플러그인<br/>명시적 등록"] --> JDFactory["JakartaDataRepositoryFactory"]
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

| 확장 지점 | 역할 | Spring Boot | Ktor |
| --- | --- | --- | --- |
| `PreparedRepositoryQuery` | 메서드별 사전 파싱 메타데이터 | `QueryMethodParser` | `JakartaDataQueryMethodParser` |
| `RepositoryRuntimeAdapter` | 프레임워크 페이징·정렬 타입 변환 | `SpringRepositoryRuntimeAdapter` | `JakartaDataRepositoryRuntimeAdapter` |
| `RepositoryEntityLifecycle` | 신규 엔티티 판별 및 저장 전 Auditing | `SpringRepositoryEntityLifecycle` (`Persistable`, `ReactiveAuditingHandler`) | `AuditingEntityLifecycle` |

`RepositoryEntityLifecycle.isNew`가 `null`을 반환하면 `EntityStateDetector`가 `@Version`이
`null`인지 확인하고, `@Version`이 없으면 `@Id`가 `null` 또는 원시 타입 기본값(0)인지 확인합니다.

### 4.2 기동 시점 준비

`RepositoryFactory`가 JDK 동적 프록시를 생성하기 전에 통합 파서가 `RepositoryMethodScanner`로
선언 메서드를 훑어 다음을 검증합니다.

- 메서드가 `suspend`이거나 허용된 기본 `Flow` 메서드(`findAll`, `findAllById`, `saveAll`)인지
- 이름과 인자 개수가 같은 중복 오버로드가 없는지
- 파생 쿼리의 모든 프로퍼티 경로가 엔티티 계층에 존재하는지 (`PropertyPathResolver`)
- `@Query` 파라미터 형식이 순수 이름 또는 연속 `?1..N`인지, 달러 인용이나 SQL 주석이 없는지
  (`QueryParameterParser`)
- `@Modifying` 반환 타입(`Int`, `Long`, `Unit`)과 문장 종류가 맞고 Native SQL이 아닌지
- `countQuery` 없는 `Page` 반환 `@Query`를 `CountQueryDeriver`가 처리할 수 있는지
- Native `@Query`에 `Sort`나 정렬된 `Pageable`/`PageRequest`가 없는지

검증에 실패하면 애플리케이션 기동이 중단됩니다.

### 4.3 프록시 호출 처리

`RepositoryInvocationHandler`는 마지막 인자가 `kotlin.coroutines.Continuation`인지 여부로
`suspend` 호출을 판별합니다.

1. `toString`, `hashCode`, `equals`는 프록시 객체 자체에서 처리합니다.
2. `Continuation`이 없는 `Flow` 기본 메서드(`findAll`, `findAllById`, `saveAll`)는 collect 시점에
   전체 결과를 메모리에 적재한 뒤 방출하는 cold `Flow`를 반환합니다.
3. `suspend` 호출은 기본 CRUD면 `CrudOperations`로, 선언 메서드면 사전 파싱된
   `PreparedRepositoryQuery` 맵을 통해 `QueryOperations`/`PaginationOperations`로 라우팅합니다.

실행 직전 `RepositoryRuntimeAdapter.adaptArguments`가 페이징·정렬 인자를
`RepositoryInvocationArguments`로 분리하고, 실행 후 `createPage`/`createSlice`가 결과를
Spring Data 또는 Jakarta Data 타입으로 감쌉니다.

### 4.4 파생 쿼리 파싱과 HQL 컴파일

`DerivedQueryParser`는 메서드 이름을 OR로 연결된 AND 조건(`Conjunction`)의 `DerivedQuery`
트리로 파싱하고, 최장 접두사 우선 카멜케이스 분해로 엔티티 프로퍼티 경로를 해석합니다.

```text
findAllByStatusAndNameContainingOrderByCreatedAtDesc
│         │      │   │           │       │
│         │      │   │           │       └─ 정렬: createdAt DESC
│         │      │   │           └─ 키워드: OrderBy
│         │      │   └─ 키워드: Containing
│         │      └─ 프로퍼티: name
│         └─ 키워드: And
└─ 접두사: findAllBy (QuerySubject.FIND)
```

`DerivedQueryHqlCompiler`는 이를 이름 파라미터(`:p0`, `:p1`, ...)를 쓰는 HQL로 컴파일하며,
런타임 `Sort`/`Order`가 들어오면 메서드 이름의 `OrderBy`를 대체합니다.

```sql
FROM Entity e WHERE (e.status = :p0 AND e.name LIKE :p1 ESCAPE '\') ORDER BY e.createdAt DESC
```

`distinct = true`이면 `SELECT DISTINCT e`가 붙으며, `COUNT`, `existsBy`(`SELECT 1 FROM ...`),
`deleteBy`(`FROM ... WHERE ...`) HQL도 같은 컴파일러가 생성합니다.

### 4.5 @Query 처리와 COUNT 도출

- `QueryParameterParser`는 파라미터 스타일(`:name` vs `?1..N`)을 검사하고 혼용, 번호 없는 `?`,
  달러 인용 리터럴, `--` 라인 주석, 중첩 `/* ... */` 주석을 거부합니다.
- `CountQueryDeriver`는 조인(명시적·암묵적 다단계 경로 포함), 프로젝션, `GROUP BY`, `HAVING`,
  집합 연산, 페이지 제한 절, 파라미터화되거나 복잡한 `ORDER BY`가 없는 단순 엔티티 쿼리에서만
  `SELECT COUNT(*) ...`(또는 `SELECT COUNT(DISTINCT alias) ...`)를 자동 생성합니다.
- `QueryAliasResolver`는 동적 `Sort` 프로퍼티에 루트 엔티티 별칭을 붙이고 단순 루트 속성 경로만
  허용합니다.

## 5. Ktor 플러그인 수명주기

`install(HibernateReactive)`는 다음 순서로 리소스를 초기화합니다.

1. **Vert.x**: 설정된 `vertx`를 사용하고, 없으면 외부 `sessionFactory`의 `Implementor` SPI에서
   조회하며, 둘 다 없으면 소유한 `Vertx.vertx()`를 생성합니다. 둘 다 지정했는데 서로 다른
   인스턴스면 실패합니다.
2. **SessionFactory**: 외부 `sessionFactory`가 없으면 `database {}`(`jdbc:` 제거)와 등록된
   엔티티 클래스로 `ReactiveServiceRegistryBuilder`를 통해 소유한 `Mutiny.SessionFactory`를
   생성합니다.
3. **핵심 컴포넌트**: `ReactiveSessionProvider`와 `ReactiveTransactionExecutor`를 생성합니다.
4. **리포지토리**: `JakartaDataRepositoryFactory`와 `AuditingEntityLifecycle(config.auditorAware)`로
   프록시를 생성합니다. 엔티티 이름은 명시된 `entityName` → `@Entity(name)` → 단순 클래스명
   순으로 결정됩니다.
5. **선택적 DI**: `dependencyInjection = true`면 `KtorDependencyInjectionBridge`가 리포지토리와
   리소스를 Ktor DI에 등록합니다(`ktor-server-di`는 `compileOnly`).

어느 단계에서든 실패하면 이미 만든 소유 리소스를 즉시 닫고 예외를 다시 던집니다.
`ApplicationStopping` 시 `HibernateReactiveResources.close()`가 `AtomicBoolean` 가드 아래 한 번
실행되어 세션 팩토리 → Vert.x 순으로 닫습니다(외부 리소스는 `closeExternalSessionFactory` 또는
`closeExternalVertx`가 `true`일 때만 닫습니다).

## 6. Spring 자동 설정

`HibernateReactiveAutoConfiguration`은 클래스패스에 `Mutiny.SessionFactory`가 있을 때
활성화되며, 모든 빈은 `@ConditionalOnMissingBean`으로 선언되어 사용자 정의 빈이 우선합니다.

| 빈 | 역할 |
| --- | --- |
| `Vertx` | `hibernate.reactive.vertx` 설정으로 생성된 인스턴스 |
| `hibernateSessionFactory` | 관리 클래스 스캔, URL 변환, JPA 속성 전달, SSL을 적용한 `SessionFactory` |
| `Mutiny.SessionFactory` (`reactiveSessionFactory`) | 언래핑된 Mutiny `SessionFactory` |
| `ReactiveSessionProvider` | `core` 기본 세션 제공자 |
| `AmbientTransactionProbe` | `SpringAmbientTransactionProbe` |
| `ReactiveTransactionExecutor` | 위 프로브가 연결된 트랜잭션 실행기 |
| `ReactiveTransactionManager` | `HibernateReactiveTransactionManager` |
| `TransactionalEventPublisher` | `@TransactionalEventListener`용 리액티브 발행자 |
| `TransactionalAwareSessionProvider` | Spring 리포지토리와 `fetch*()`가 사용하는 세션 제공자 |

추가 자동 설정:

- **트랜잭션 관리 (Boot 4)**: `HibernateReactiveTransactionManagementAutoConfiguration`은
  `AbstractTransactionManagementConfiguration` 빈이 없을 때 `@EnableTransactionManagement`를
  활성화합니다(Boot 3은 자체 자동 설정이 이를 제공합니다).
- **리포지토리 등록**: `HibernateReactiveRepositoryAutoConfiguration`이
  `HibernateReactiveRepositoryRegistrar`를 등록해 `@SpringBootApplication` 패키지의
  `CoroutineCrudRepository` 하위 인터페이스를 스캔하고 `HibernateReactiveRepositoryFactoryBean`을
  등록합니다. `@EnableHibernateReactiveRepositories`는 스캔 대상을 지정 패키지로 대체합니다.
- **Auditing**: `AuditingAutoConfiguration`은 `ReactiveAuditingHandler`를 생성합니다
  (`ReactiveAuditorAware` 빈이 둘 이상이면 실패). `SpringRepositoryEntityLifecycle.beforeSave`가
  `@CreatedBy`/`@LastModifiedBy`를 채우고, `AuditingEntityListener`가 `@PrePersist`/`@PreUpdate`
  시점에 `@CreatedDate`/`@LastModifiedDate`를 채웁니다.
- **이벤트 루프 공유**: `VertxEventLoopSharingAutoConfiguration`은 리액티브 웹 앱에서
  `spring.jpa.properties.hibernate.reactive.vertx.share-event-loops=true`일 때 활성화되어,
  Boot 3/4의 Netty 웹 서버 자동 설정보다 먼저 `VertxLoopResources` 기반 `ReactorResourceFactory`를
  등록합니다.
- **데이터베이스 초기화 순서**: `META-INF/spring.factories`에 등록된
  `HibernateReactiveDependsOnDatabaseInitializationDetector`가 `org.hibernate.SessionFactory`와
  `Mutiny.SessionFactory` 빈을 감지 대상으로 보고해, Spring Boot가 세션 팩토리 생성 전에
  Liquibase·Flyway·SQL 스크립트 초기화를 먼저 실행하도록 합니다. `HibernateReactiveAutoConfiguration`은
  `DatabaseInitializationDependencyConfigurer`도 조건부로 임포트합니다.
- **관측성**: 클래스패스에 `ObservationRegistry`와 `MeterRegistry`가 있고 `observability.enabled`가
  `false`가 아니면 `HibernateReactiveObservabilityAutoConfiguration`이 활성화되어
  `MicrometerHibernateReactiveObserver`를 등록합니다. 이 구현체는 Micrometer 의존성이 없는
  `@InternalHrcApi` 훅(`ReactivePersistenceObserver`, `RepositoryQueryObserver`)과
  `TransactionManagerObserver`에 연결됩니다.
- **헬스 인디케이터**: `HibernateReactiveHealthProbe`는 `Mutiny.SessionFactory`에 설정된 네이티브
  검증 쿼리를 리액티브 타임아웃과 함께 실행합니다. 각 스타터 모듈은 Boot 3(`actuate.health`)과
  Boot 4(`boot.health.contributor`) 패키지에 맞춘 `HibernateReactiveHealthContributorAutoConfiguration`을
  제공합니다.
