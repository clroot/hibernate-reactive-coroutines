package io.clroot.hibernate.reactive.repository.runtime

import io.clroot.hibernate.reactive.ReactiveSessionOperations
import io.clroot.hibernate.reactive.repository.CoroutineCrudRepository
import io.clroot.hibernate.reactive.repository.query.QueryParameterStyle
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.smallrye.mutiny.Uni
import io.smallrye.mutiny.coroutines.awaitSuspending
import jakarta.data.page.Page
import jakarta.data.page.PageRequest
import jakarta.persistence.metamodel.Metamodel
import org.hibernate.reactive.mutiny.Mutiny

private data class ObservedEntity(val id: Long?, val name: String)

private interface ObservedRepository : CoroutineCrudRepository<ObservedEntity, Long> {
    suspend fun findByName(name: String): ObservedEntity?

    suspend fun findCustomByName(name: String): ObservedEntity?

    suspend fun findPagedByName(name: String, pageRequest: PageRequest): Page<ObservedEntity>
}

class RepositoryQueryObserverTest : DescribeSpec({
    describe("RepositoryQueryObserver") {
        it(
            "notifies observer with repository, method, and query kind across CRUD, derived, annotated, and pagination",
        ) {
            val session = mockk<Mutiny.Session>()
            val countQuery = mockk<Mutiny.SelectionQuery<Long>>()
            val singleQuery = mockk<Mutiny.SelectionQuery<ObservedEntity>>()
            val pagedQuery = mockk<Mutiny.SelectionQuery<ObservedEntity>>()
            val metamodel = mockk<Metamodel>(relaxed = true)

            every { session.createQuery("SELECT COUNT(e) FROM ObservedEntity e", Long::class.java) } returns countQuery
            every { countQuery.singleResult } returns Uni.createFrom().item(1L)

            every {
                session.createQuery("FROM ObservedEntity e WHERE e.name = :p0", ObservedEntity::class.java)
            } returns
                singleQuery
            every { singleQuery.setParameter("p0", "alice") } returns singleQuery
            every { singleQuery.singleResultOrNull } returns Uni.createFrom().item(ObservedEntity(1L, "alice"))

            every {
                session.createQuery("SELECT e FROM ObservedEntity e WHERE e.name = :name", ObservedEntity::class.java)
            } returns singleQuery
            every { singleQuery.setParameter("name", "alice") } returns singleQuery

            every {
                session.createQuery(
                    "FROM ObservedEntity e WHERE e.name = :p0 ORDER BY e.id ASC",
                    ObservedEntity::class.java,
                )
            } returns
                pagedQuery
            every { pagedQuery.setParameter("p0", "alice") } returns pagedQuery
            every { pagedQuery.setFirstResult(0) } returns pagedQuery
            every { pagedQuery.setMaxResults(10) } returns pagedQuery
            every { pagedQuery.resultList } returns Uni.createFrom().item(listOf(ObservedEntity(1L, "alice")))

            val sessionOps = object : ReactiveSessionOperations {
                override suspend fun <T> read(block: (Mutiny.Session) -> Uni<T>): T = block(session).awaitSuspending()
                override suspend fun <T> write(block: (Mutiny.Session) -> Uni<T>): T = block(session).awaitSuspending()
            }

            val observed = mutableListOf<Triple<String, String, String>>()
            val observer = object : RepositoryQueryObserver {
                override suspend fun <T> observeQuery(
                    repository: String,
                    method: String,
                    queryKind: String,
                    block: suspend () -> T,
                ): T {
                    observed += Triple(repository, method, queryKind)
                    return block()
                }
            }

            val queryMethods = mapOf(
                "findByName#1" to PreparedRepositoryQuery(
                    methodName = "findByName",
                    hql = "FROM ObservedEntity e WHERE e.name = :p0",
                    countHql = null,
                    parameterBindings = emptyList(),
                    returnType = RepositoryQueryReturnType.SINGLE,
                    queryKind = RepositoryQueryKind.DERIVED,
                ),
                "findCustomByName#1" to PreparedRepositoryQuery(
                    methodName = "findCustomByName",
                    hql = "SELECT e FROM ObservedEntity e WHERE e.name = :name",
                    countHql = null,
                    parameterBindings = emptyList(),
                    returnType = RepositoryQueryReturnType.SINGLE,
                    queryKind = RepositoryQueryKind.ANNOTATED,
                    parameterStyle = QueryParameterStyle.NAMED,
                    parameterNames = listOf("name"),
                    resultClass = ObservedEntity::class.java,
                ),
                "findPagedByName#2" to PreparedRepositoryQuery(
                    methodName = "findPagedByName",
                    hql = "FROM ObservedEntity e WHERE e.name = :p0 ORDER BY e.id ASC",
                    countHql = "SELECT COUNT(e) FROM ObservedEntity e WHERE e.name = :p0",
                    parameterBindings = emptyList(),
                    returnType = RepositoryQueryReturnType.PAGE,
                    queryKind = RepositoryQueryKind.DERIVED,
                ),
            )

            val proxy = RepositoryFactory(
                sessionOperations = sessionOps,
                metamodel = metamodel,
                runtimeAdapter = io.clroot.hibernate.reactive.repository.JakartaDataRepositoryRuntimeAdapter,
                entityLifecycle = RepositoryEntityLifecycle.NONE,
                queryObserver = observer,
            ).create(
                repositoryInterface = ObservedRepository::class.java,
                entityClass = ObservedEntity::class.java,
                idClass = Long::class.java,
                entityName = "ObservedEntity",
                queryMethods = queryMethods,
            )

            proxy.count() shouldBe 1L
            proxy.findByName("alice")?.name shouldBe "alice"
            proxy.findCustomByName("alice")?.name shouldBe "alice"
            proxy.findPagedByName("alice", PageRequest.ofPage(1, 10, true)).content().size shouldBe 1

            observed.shouldContainExactly(
                Triple("ObservedRepository", "count", "crud"),
                Triple("ObservedRepository", "findByName", "derived"),
                Triple("ObservedRepository", "findCustomByName", "annotated"),
                Triple("ObservedRepository", "findPagedByName", "pagination"),
            )
        }

        it("invokes observer even when query execution throws") {
            val session = mockk<Mutiny.Session>()
            val metamodel = mockk<Metamodel>(relaxed = true)
            every { session.find(ObservedEntity::class.java, 1L) } returns
                Uni.createFrom().failure(IllegalStateException("db down"))

            val sessionOps = object : ReactiveSessionOperations {
                override suspend fun <T> read(block: (Mutiny.Session) -> Uni<T>): T = block(session).awaitSuspending()
                override suspend fun <T> write(block: (Mutiny.Session) -> Uni<T>): T = block(session).awaitSuspending()
            }

            var recordedMethod: String? = null
            val observer = object : RepositoryQueryObserver {
                override suspend fun <T> observeQuery(
                    repository: String,
                    method: String,
                    queryKind: String,
                    block: suspend () -> T,
                ): T {
                    recordedMethod = "$repository.$method:$queryKind"
                    return block()
                }
            }

            val proxy = RepositoryFactory(
                sessionOperations = sessionOps,
                metamodel = metamodel,
                runtimeAdapter = RepositoryRuntimeAdapter.DEFAULT,
                entityLifecycle = RepositoryEntityLifecycle.NONE,
                queryObserver = observer,
            ).create(
                repositoryInterface = ObservedRepository::class.java,
                entityClass = ObservedEntity::class.java,
                idClass = Long::class.java,
                entityName = "ObservedEntity",
            )

            shouldThrow<IllegalStateException> {
                proxy.findById(1L)
            }
            recordedMethod shouldBe "ObservedRepository.findById:crud"
        }
    }
})
