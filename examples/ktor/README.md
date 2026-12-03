# Ktor Example

Runnable Ktor 3 demo (`examples/ktor`) verified against PostgreSQL in CI without any Spring
runtime dependencies.

## What It Demonstrates

- Explicit `HibernateReactive` plugin installation and `repository<R, T, ID>()` registration
- Programmatic `transactional {}` and `readOnly {}` workflows via `hibernateTransactionExecutor`
- Auditing with Hibernate `@CreationTimestamp` / `@UpdateTimestamp` and library `@CreatedBy` /
  `@LastModifiedBy` backed by `auditorAware = ReactiveAuditorAware { ... }`
- Association fetching via `@Query` with `LEFT JOIN FETCH`
- Derived query with Jakarta Data `PageRequest` and `Sort` returning `Page<KtorDemoMember>`

## Configuration

Connection settings in [KtorExample.kt](src/main/kotlin/io/clroot/examples/ktor/KtorExample.kt) read
the following environment variables:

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

./gradlew :examples:ktor:run
curl --request POST http://localhost:8081/demo
```

Expected response:

```text
ktor-demo-ok:platform:3:alice:2:true:demo-user:true
```

CI asserts this exact output on every pull request and push to `main`.
