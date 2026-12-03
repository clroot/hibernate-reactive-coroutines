# Spring Data JPA에서 마이그레이션

[English](migration.md) | **한국어**

[1장](#1-호환-범위)에서 사용 중인 기능의 지원 여부를 확인하고, [2장](#2-마이그레이션-단계)
순서대로 코드를 전환한 뒤, [3장](#3-동작-차이)에서 실행 결과가 달라질 수 있는 지점을 점검하세요.

## 1. 호환 범위

✅ 그대로 동작 · ⚠️ 제한 있음 · ❌ 미지원.

### 1.1 리포지토리

| 기능 | 지원 | 비고 |
| --- | :---: | --- |
| `CrudRepository` 메서드 | ✅ | `save`, `findById`, `findAll`, `delete*` 등 |
| `findBy*` 파생 쿼리 | ✅ | `read*`, `get*`, `query*`, `search*`, `stream*`, `Distinct`, `First[N]`/`Top[N]` 지원 |
| `countBy*`, `existsBy*`, `deleteBy*` | ✅ | `deleteBy*` / `removeBy*`는 `Unit`, `Int`, `Long` 반환 가능 |
| LIKE 및 비교 연산 | ✅ | `Containing`, `StartingWith`, `EndingWith`, `Between`, `In`, `IsEmpty` 등 |
| `@Query` (JPQL) | ✅ | 이름(`:name`)·연속 위치(`?1`) 파라미터 |
| `@Query` 스칼라·집계·DTO 결과 | ✅ | HQL `SELECT new ...` 생성자 표현식 |
| `@Query` (Native SQL) | ⚠️ | 읽기 전용. `Page` 반환 시 `countQuery` 필수, 동적 `Sort` 미지원 |
| `@Modifying` | ⚠️ | JPQL만 지원 (`Int`, `Long`, `Unit` 반환) |
| `Page`, `Slice`, `Sort` | ✅ | |
| Specification, Query by Example | ❌ | JPQL `@Query`로 작성 |
| 인터페이스 프로젝션, `Tuple`·배열 반환 | ❌ | 생성자 DTO 프로젝션 사용 |
| `@EntityGraph` | ❌ | `LEFT JOIN FETCH` 또는 `TransactionalAwareSessionProvider.fetch()` |

### 1.2 트랜잭션

| 기능 | 지원 | 비고 |
| --- | :---: | --- |
| `@Transactional`, `readOnly`, `timeout` | ✅ | PostgreSQL에서는 `timeout`이 `SET LOCAL statement_timeout`으로도 적용됨 |
| `@Transactional(isolation = ...)` | ⚠️ | PostgreSQL·MySQL/MariaDB 지원, 그 외 DB는 `InvalidIsolationLevelException` |
| `Propagation.REQUIRED` | ✅ | 기본값 |
| `Propagation.REQUIRES_NEW` | ⚠️ | 최상위 호출은 동작하지만 중첩 호출은 커넥션 풀 고갈 위험으로 미지원 |
| 프로그래밍 방식 트랜잭션 | ✅ | `ReactiveTransactionExecutor` (`transactional {}`, `readOnly {}`) |
| `@TransactionalEventListener` | ✅ | 리액티브 `TransactionalEventPublisher` 빈으로 발행 |

### 1.3 JPA 동작

| 기능 | 지원 | 비고 |
| --- | :---: | --- |
| Dirty Checking, 1차 캐시 | ✅ | |
| 낙관적 락 (`@Version`) | ✅ | |
| 엔티티 생명주기 콜백 | ✅ | `@PrePersist`, `@PreUpdate`, `@PreRemove` 등 |
| Auditing | ✅ | `@CreatedDate`, `@LastModifiedDate`, `@CreatedBy`, `@LastModifiedBy` |
| Lazy Loading | ⚠️ | 동기 방식 미지원. `FETCH JOIN` 또는 `fetch()` 사용 |
| 비관적 락 | ✅ | `find...` 및 HQL `@Query`에서 `@Lock(LockModeType.PESSIMISTIC_WRITE)`·`PESSIMISTIC_READ` 지원 |

### 1.4 기동 시점 검증

미지원 기능과 잘못된 리포지토리 선언은 첫 호출 시점이 아니라 **기동 시점에** 거부됩니다.
마이그레이션 후 애플리케이션을 한 번 기동하면 남은 문제를 대부분 바로 찾을 수 있습니다.

| 거부되는 선언 | 해결 방법 |
| --- | --- |
| `suspend`가 아닌 쿼리 메서드 (`Flow` 반환 포함) | `suspend fun ...: List<T>`로 선언 |
| 이름과 인자 개수가 같은 오버로드 | 메서드 이름 구분 |
| `Top`/`First`와 `Pageable` 동시 사용 | 둘 중 하나만 사용 |
| Native `@Query`에 `Sort` 또는 정렬된 `Pageable` | SQL 내부에 `ORDER BY` 작성 |
| Native `@Modifying` | JPQL로 변경 |
| 비-`String` 프로퍼티의 `IgnoreCase` | `IgnoreCase` 제거 |
| 미지원 파생 키워드 (`Near`, `Within`, `Regex`, `Exists`) | `@Query`로 작성 |
| COUNT를 자동 도출할 수 없는 `Page` 반환 `@Query` | `countQuery` 명시 |

## 2. 마이그레이션 단계

### 2.1 의존성 변경

**Spring Boot 3.5**에서는 `spring-boot-starter-data-jpa`를 제거해야 합니다. Spring Framework
6이 Hibernate ORM 7을 실행할 수 없어 두 스타터가 공존할 수 없습니다. **Spring Boot 4.0**에서는
필요 시 공존할 수 있습니다.

```kotlin
val hrcVersion = "2.1.0"

dependencies {
    // Spring Boot 3.5에서는 제거:
    // implementation("org.springframework.boot:spring-boot-starter-data-jpa")

    // 추가:
    implementation("io.clroot:hibernate-reactive-coroutines-spring-boot-starter:$hrcVersion")
    // Spring Boot 4.0인 경우:
    // implementation("io.clroot:hibernate-reactive-coroutines-spring-boot-starter-boot4:$hrcVersion")

    runtimeOnly("io.vertx:vertx-pg-client:5.1.10") // 또는 vertx-mysql-client
}
```

기존 `spring.datasource`와 `spring.jpa` 설정은 그대로 유지합니다.

### 2.2 리포지토리 인터페이스 수정

기본 인터페이스를 Spring Data `CoroutineCrudRepository`로 바꾸고, 모든 쿼리 메서드에 `suspend`를
붙이며, 쿼리 어노테이션 import를 `io.clroot.hibernate.reactive.repository.query.*`로 변경합니다.

```kotlin
// 변경 전
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query

interface UserRepository : JpaRepository<User, Long> {
    fun findByEmail(email: String): User?

    @Query("SELECT u FROM User u WHERE u.status = :status")
    fun findByStatus(status: Status): List<User>
}

// 변경 후
import io.clroot.hibernate.reactive.repository.query.Query
import org.springframework.data.repository.kotlin.CoroutineCrudRepository

interface UserRepository : CoroutineCrudRepository<User, Long> {
    suspend fun findByEmail(email: String): User?

    @Query("SELECT u FROM User u WHERE u.status = :status")
    suspend fun findByStatus(status: Status): List<User>
}
```

`flush()`, `saveAndFlush()`, `getReferenceById()`는 제공되지 않습니다. flush는 트랜잭션 커밋
시 자동 실행되며, 참조 프록시는 `findById()`로 대체합니다.

### 2.3 서비스 및 컨트롤러 계층 수정

리포지토리를 호출하는 메서드부터 컨트롤러까지 `suspend`를 전파합니다. `findById()`가 `Optional<T>`
대신 nullable `T?`를 반환하므로 `orElseThrow`는 `?:`로 바꿉니다.

```kotlin
// 변경 전
@Transactional
fun rename(id: Long, name: String): User {
    val user = userRepository.findById(id).orElseThrow { NotFoundException() }
    user.name = name
    return user
}

// 변경 후
@Transactional
suspend fun rename(id: Long, name: String): User {
    val user = userRepository.findById(id) ?: throw NotFoundException()
    user.name = name
    return user
}
```

`@CreatedDate`/`@LastModifiedDate`를 쓴다면 엔티티에 `@EntityListeners(AuditingEntityListener::class)`를
추가하고, `@CreatedBy`/`@LastModifiedBy`를 쓴다면 ThreadLocal `SecurityContextHolder` 대신
`ReactiveSecurityContextHolder`를 읽는 `ReactiveAuditorAware` 빈을 등록하세요.

### 2.4 Lazy Loading 변환

암묵적 지연 로딩 접근을 명시적 로딩으로 변경합니다. 초기화되지 않은 연관관계에 접근하면
컬렉션은 `HR000056`, 엔티티는 `HR000037` 예외가 발생합니다.

```kotlin
// 변경 전
val parent = parentRepository.findById(id).orElseThrow()
parent.children.size

// 변경 후 (권장): FETCH JOIN
@Query("SELECT p FROM Parent p LEFT JOIN FETCH p.children WHERE p.id = :id")
suspend fun findByIdWithChildren(id: Long): Parent?

// 변경 후 (대안, @Transactional 내부): fetch()
val parent = parentRepository.findById(id) ?: throw NotFoundException()
sessionProvider.fetch(parent, Parent::children)
```

자세한 내용은 [사용 가이드 5장](usage-guide.ko.md#5-연관관계-로딩)을 참고하세요.

### 2.5 미지원 기능 대체

**`@EntityGraph` → FETCH JOIN**

```kotlin
// 변경 전
@EntityGraph(attributePaths = ["children", "address"])
fun findById(id: Long): Parent?

// 변경 후
@Query("""
    SELECT p FROM Parent p
    LEFT JOIN FETCH p.children
    LEFT JOIN FETCH p.address
    WHERE p.id = :id
""")
suspend fun findByIdWithDetails(id: Long): Parent?
```

**중첩 `REQUIRES_NEW` → 트랜잭션 이벤트.** 부모 트랜잭션과 독립적으로 커밋되어야 하는 후속
작업은 `TransactionalEventPublisher`로 발행하고 `@TransactionalEventListener`로 처리합니다.

```kotlin
// 변경 전
@Transactional(propagation = Propagation.REQUIRES_NEW)
fun audit(event: AuditEvent) { ... }

// 변경 후
@Transactional
suspend fun placeOrder(command: PlaceOrderCommand) {
    orders.save(Order.create(command))
    events.publishEvent(OrderPlaced(command.orderId)).awaitSingleOrNull()
}

@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
fun audit(event: OrderPlaced) { ... }
```

이벤트 발행 규칙은 [사용 가이드 4.5절](usage-guide.ko.md#45-트랜잭션-이벤트-spring-boot-전용)에
정리되어 있습니다.

**Native `@Modifying` → JPQL**

```kotlin
// 변경 전
@Modifying
@Query(value = "UPDATE users SET status = ?1", nativeQuery = true)
fun updateStatus(status: String): Int

// 변경 후
@Modifying
@Query("UPDATE User u SET u.status = :status")
suspend fun updateStatus(status: Status): Int
```

**Specification / Query by Example → nullable 파라미터를 받는 `@Query`**

```kotlin
@Query("""
    SELECT u FROM User u
    WHERE (:status IS NULL OR u.status = :status)
      AND (:name IS NULL OR u.name LIKE CONCAT('%', :name, '%'))
""")
suspend fun search(status: Status?, name: String?, pageable: Pageable): Page<User>
```

### 2.6 테스트 수정

코루틴 테스트는 `runTest` 또는 `runBlocking`으로 실행하고, 트랜잭션 내부에 블로킹 호출이
남아 있지 않도록 `hibernate-reactive-coroutines-blockhound`
([사용 가이드 6장](usage-guide.ko.md#6-블로킹-호출-탐지))를 테스트에 추가해 검증하세요.

## 3. 동작 차이

| 항목 | Spring Data JPA | 이 라이브러리 |
| --- | --- | --- |
| `findAll()` 반환 타입 | `List<T>` | `Flow<T>` (cold, 비스트리밍: 전체 결과를 로드한 뒤 방출) |
| `Containing` 등의 와일드카드 | `%`, `_` 이스케이프 | `%`, `_`, `\`까지 이스케이프. `Like`는 패턴 그대로 전달 |
| `IgnoreCase` | 방언에 따름 | 양쪽 `LOWER()` 비교. `String` 프로퍼티 전용 |
| `@Query` + `Sort` | `ORDER BY` 뒤에 추가 | JPQL은 동일. Native 쿼리는 기동 시 거부 |
| `@Transactional` 안의 프로그래밍 방식 트랜잭션 | 기존 트랜잭션 참여 | 동일. 단, `readOnly = true` 안에서 쓰기 시작 시 `ReadOnlyTransactionException` |
| 트랜잭션 내부 블로킹 호출 | 허용 | 금지 (Vert.x 이벤트 루프 중단) |

삭제 방식(조회 후 제거), `save()` 반환 규칙(신규 엔티티는 인자 그대로 persist, 기존 엔티티는
merge), `@Modifying(clearAutomatically = true)` 동작은 Spring Data JPA와 같습니다.

## 4. 체크리스트

- [ ] (Boot 3.5) `spring-boot-starter-data-jpa` 제거 후 스타터와 Vert.x SQL 클라이언트 추가
- [ ] 리포지토리가 `CoroutineCrudRepository`를 상속하고 메서드가 모두 `suspend`임
- [ ] `@Query`, `@Param`, `@Modifying` import를 `io.clroot.hibernate.reactive.repository.query.*`로 변경
- [ ] 서비스와 컨트롤러에 `suspend`를 전파하고 `Optional`을 nullable 처리로 전환
- [ ] 암묵적 지연 로딩을 `FETCH JOIN` 또는 `fetch()`로 대체
- [ ] `@EntityGraph`, 중첩 `REQUIRES_NEW`, Native `@Modifying`, Specification을 대체
- [ ] 리액티브 컨텍스트에 맞게 Auditing 리스너 / `ReactiveAuditorAware` 수정
- [ ] 테스트를 `runTest`로 감싸고 BlockHound로 블로킹 호출 없음 검증
- [ ] 기동 시 리포지토리 검증 오류 없이 부팅 확인
