package io.clroot.hibernate.reactive.repository.query

import io.clroot.hibernate.reactive.ReactiveSessionOperations
import io.clroot.hibernate.reactive.repository.JakartaDataQueryMethodParser
import io.clroot.hibernate.reactive.repository.runtime.PaginationOperations
import io.clroot.hibernate.reactive.repository.runtime.PreparedRepositoryQuery
import io.clroot.hibernate.reactive.repository.runtime.QueryOperations
import io.clroot.hibernate.reactive.repository.runtime.RepositoryPageRequest
import io.clroot.hibernate.reactive.repository.runtime.RepositoryQueryKind
import io.clroot.hibernate.reactive.repository.runtime.RepositoryQueryReturnType
import io.clroot.hibernate.reactive.repository.runtime.RepositoryRuntimeAdapter
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.smallrye.mutiny.Uni
import io.smallrye.mutiny.coroutines.awaitSuspending
import jakarta.data.page.Page
import jakarta.data.page.PageRequest
import jakarta.persistence.LockModeType
import org.hibernate.reactive.mutiny.Mutiny

class LockModeQueryTest : DescribeSpec({
    val parser = JakartaDataQueryMethodParser(LockTestEntity::class.java)

    fun parseValid(methodName: String) = parser.parse(
        ValidLockRepository::class.java.methods.single { it.name == methodName },
    )

    fun parseInvalid(methodName: String) = parser.parse(
        InvalidLockRepository::class.java.methods.single { it.name == methodName },
    )

    describe("@Lock parsing and validation") {
        it("captures lock mode on derived find and annotated @Query methods") {
            parseValid("findLockedByName").lockMode shouldBe LockModeType.PESSIMISTIC_WRITE
            parseValid("findWithReadLock").lockMode shouldBe LockModeType.PESSIMISTIC_READ
            parseValid("findPagedLocked").lockMode shouldBe LockModeType.OPTIMISTIC
            parseValid("findByName").lockMode shouldBe null
        }

        it("rejects @Lock on @Modifying, native @Query, and non-find derived queries") {
            shouldThrow<IllegalStateException> { parseInvalid("lockModifying") }
                .message shouldContain "@Modifying"
            shouldThrow<IllegalStateException> { parseInvalid("lockNative") }
                .message shouldContain "native @Query"
            shouldThrow<IllegalStateException> { parseInvalid("existsByName") }
                .message shouldContain "find queries"
            shouldThrow<IllegalStateException> { parseInvalid("countByName") }
                .message shouldContain "find queries"
            shouldThrow<IllegalStateException> { parseInvalid("deleteByName") }
                .message shouldContain "find queries"
        }
    }

    describe("runtime lock execution") {
        it("applies write lock modes on a write session") {
            listOf(
                LockModeType.PESSIMISTIC_WRITE,
                LockModeType.PESSIMISTIC_FORCE_INCREMENT,
                LockModeType.OPTIMISTIC_FORCE_INCREMENT,
                LockModeType.WRITE,
            ).forEach { mode ->
                val fixture = LockExecutionFixture()
                val entity = LockTestEntity(1L, "alpha")
                val query = mockk<Mutiny.SelectionQuery<LockTestEntity>>()
                val hql = "FROM LockTestEntity e WHERE e.name = :p0"
                every { fixture.session.createQuery(hql, LockTestEntity::class.java) } returns query
                every { query.setParameter("p0", "alpha") } returns query
                every { query.setLockMode(mode) } returns query
                every { query.singleResultOrNull } returns Uni.createFrom().item(entity)

                fixture.queryOperations.executeSingleQuery(hql, listOf("alpha"), lockMode = mode) shouldBe entity
                fixture.writeCalls shouldBe 1
                fixture.readCalls shouldBe 0
                verify(exactly = 1) { query.setLockMode(mode) }
            }
        }

        it("applies read and optimistic lock modes on a read session") {
            listOf(
                LockModeType.PESSIMISTIC_READ,
                LockModeType.OPTIMISTIC,
                LockModeType.READ,
                LockModeType.NONE,
            ).forEach { mode ->
                val fixture = LockExecutionFixture()
                val entities = listOf(LockTestEntity(1L, "alpha"))
                val prepared = PreparedRepositoryQuery(
                    methodName = "findWithLock",
                    hql = "FROM LockTestEntity e WHERE e.name = :name",
                    countHql = null,
                    parameterBindings = emptyList(),
                    returnType = RepositoryQueryReturnType.LIST,
                    queryKind = RepositoryQueryKind.ANNOTATED,
                    parameterStyle = QueryParameterStyle.NAMED,
                    parameterNames = listOf("name"),
                    resultClass = LockTestEntity::class.java,
                    lockMode = mode,
                )
                val query = mockk<Mutiny.SelectionQuery<Any>>()
                every { fixture.session.createQuery(prepared.hql, LockTestEntity::class.java as Class<Any>) } returns
                    query
                every { query.setLockMode(mode) } returns query
                every { query.setParameter("name", "alpha") } returns query
                every { query.resultList } returns Uni.createFrom().item(entities)

                fixture.queryOperations.executeListAnnotatedQuery(prepared, listOf("alpha")) shouldBe entities
                fixture.readCalls shouldBe 1
                fixture.writeCalls shouldBe 0
                verify(exactly = 1) { query.setLockMode(mode) }
            }
        }

        it("locks paged content queries without locking count queries") {
            val fixture = LockExecutionFixture()
            val entities = listOf(LockTestEntity(1L, "a"), LockTestEntity(2L, "b"))
            val prepared = PreparedRepositoryQuery(
                methodName = "findPaged",
                hql = "FROM LockTestEntity e",
                countHql = "SELECT COUNT(*) FROM LockTestEntity e",
                parameterBindings = emptyList(),
                returnType = RepositoryQueryReturnType.PAGE,
                queryKind = RepositoryQueryKind.DERIVED,
                resultClass = LockTestEntity::class.java,
                lockMode = LockModeType.PESSIMISTIC_WRITE,
            )
            val contentQuery = mockk<Mutiny.SelectionQuery<LockTestEntity>>()
            val countQuery = mockk<Mutiny.SelectionQuery<Long>>()

            every { fixture.session.createQuery("FROM LockTestEntity e", LockTestEntity::class.java) } returns
                contentQuery
            every { contentQuery.setFirstResult(0) } returns contentQuery
            every { contentQuery.setMaxResults(2) } returns contentQuery
            every { contentQuery.setLockMode(LockModeType.PESSIMISTIC_WRITE) } returns contentQuery
            every { contentQuery.resultList } returns Uni.createFrom().item(entities)

            every {
                fixture.session.createQuery("SELECT COUNT(*) FROM LockTestEntity e", Long::class.javaObjectType)
            } returns countQuery
            every { countQuery.singleResult } returns Uni.createFrom().item(5L)

            val request = RepositoryPageRequest(offset = 0L, pageSize = 2)
            fixture.paginationOperations.executePageQuery(prepared, emptyList(), request)

            fixture.writeCalls shouldBe 1
            fixture.readCalls shouldBe 1
            verify(exactly = 1) { contentQuery.setLockMode(LockModeType.PESSIMISTIC_WRITE) }
            verify(exactly = 0) { countQuery.setLockMode(any<LockModeType>()) }
        }
    }
})

private data class LockTestEntity(
    val id: Long,
    val name: String,
)

private interface ValidLockRepository {
    suspend fun findByName(name: String): LockTestEntity?

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    suspend fun findLockedByName(name: String): LockTestEntity?

    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("SELECT e FROM LockTestEntity e WHERE e.name = :name")
    suspend fun findWithReadLock(@Param("name") name: String): LockTestEntity?

    @Lock(LockModeType.OPTIMISTIC)
    @Query("FROM LockTestEntity e WHERE e.name = :name")
    suspend fun findPagedLocked(@Param("name") name: String, pageRequest: PageRequest): Page<LockTestEntity>
}

private interface InvalidLockRepository {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Modifying
    @Query("UPDATE LockTestEntity e SET e.name = :name")
    suspend fun lockModifying(@Param("name") name: String): Int

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT * FROM lock_test_entity WHERE name = :name", nativeQuery = true)
    suspend fun lockNative(@Param("name") name: String): LockTestEntity?

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    suspend fun existsByName(name: String): Boolean

    @Lock(LockModeType.PESSIMISTIC_READ)
    suspend fun countByName(name: String): Long

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    suspend fun deleteByName(name: String): Int
}

private class LockExecutionFixture : ReactiveSessionOperations {
    val session = mockk<Mutiny.Session>()
    val queryOperations = QueryOperations(LockTestEntity::class.java, this, mockk())
    private val runtimeAdapter = mockk<RepositoryRuntimeAdapter> {
        every { pageQueryLimit(any()) } answers { firstArg<RepositoryPageRequest>().pageSize }
        every { shouldRequestTotal(any()) } returns true
        every { createPage(any(), any(), any()) } answers { firstArg<List<*>>() }
    }
    val paginationOperations = PaginationOperations(
        entityClass = LockTestEntity::class.java,
        entityName = "LockTestEntity",
        sessionOperations = this,
        queryOperations = queryOperations,
        runtimeAdapter = runtimeAdapter,
    )
    var readCalls = 0
        private set
    var writeCalls = 0
        private set

    override suspend fun <T> read(block: (Mutiny.Session) -> Uni<T>): T {
        readCalls++
        return block(session).awaitSuspending()
    }

    override suspend fun <T> write(block: (Mutiny.Session) -> Uni<T>): T {
        writeCalls++
        return block(session).awaitSuspending()
    }
}
