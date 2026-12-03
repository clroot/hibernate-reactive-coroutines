# Spring Boot Example

Runnable Spring Boot 4 demo (`examples/spring-boot`) verified against PostgreSQL in CI.

## What It Demonstrates

- Auto-configured `CoroutineCrudRepository` scanning (`DemoTeamRepository`, `DemoMemberRepository`)
- `@Transactional` write and `@Transactional(readOnly = true)` workflows
- Spring Data auditing with `AuditingEntityListener` (`@CreatedDate`, `@LastModifiedDate`,
  `@CreatedBy`, `@LastModifiedBy`) and a `ReactiveAuditorAware` bean
- Explicit lazy association loading via `TransactionalAwareSessionProvider.fetch`
- Eager association loading via `@Query` with `LEFT JOIN FETCH`
- Derived query with `Pageable` and `Sort` returning `Page<DemoMember>`

## Configuration

Defaults in [application.yaml](src/main/resources/application.yaml) can be overridden with
environment variables:

| Variable | Purpose | Default |
| --- | --- | --- |
| `DB_HOST` | PostgreSQL host | `localhost` |
| `DB_PORT` | PostgreSQL port | `5432` |
| `DB_NAME` | Database name | `hrc` |
| `DB_USER` | Database username | `hrc` |
| `DB_PASSWORD` | Database password | `hrc` |

## Running Locally

Start PostgreSQL, run the application, and invoke `/demo`:

```shell
docker run --detach --rm --name hrc-postgres \
  --publish 5432:5432 \
  --env POSTGRES_DB=hrc \
  --env POSTGRES_USER=hrc \
  --env POSTGRES_PASSWORD=hrc \
  postgres:16-alpine

./gradlew :examples:spring-boot:run
curl --request POST http://localhost:8080/demo
```

Expected response:

```text
spring-demo-ok:platform:3:alice:2:true:demo-user:true
```

CI asserts this exact output on every pull request and push to `main`.
