package io.clroot.hibernate.reactive.repository.runtime

import io.clroot.hibernate.reactive.ReactiveSessionOperations
import io.clroot.hibernate.reactive.repository.query.derived.QueryOrder
import jakarta.persistence.LockModeType

/** Executes framework-neutral page and slice queries. */
internal class PaginationOperations<T : Any>(
    private val entityClass: Class<T>,
    private val entityName: String,
    private val sessionOperations: ReactiveSessionOperations,
    private val queryOperations: QueryOperations<T>,
    private val runtimeAdapter: RepositoryRuntimeAdapter,
) {
    suspend fun findAllWithPageRequest(request: RepositoryPageRequest): Any {
        val baseHql = "FROM $entityName e"
        val sortClause = queryOperations.buildSortClause(request.sort)
        val hql = if (sortClause.isNotEmpty()) "$baseHql ORDER BY $sortClause" else baseHql
        val countHql = "SELECT COUNT(e) FROM $entityName e"

        val content = executeWithPaging(hql, emptyList(), runtimeAdapter.pageQueryLimit(request), request.offset)
        val totalElements = calculateTotalElements(content, request, countHql, emptyList())
        return runtimeAdapter.createPage(content, request, totalElements)
    }

    suspend fun findAllWithSort(sort: List<QueryOrder>): List<T> {
        val baseHql = "FROM $entityName e"
        val sortClause = queryOperations.buildSortClause(sort)
        val hql = if (sortClause.isNotEmpty()) "$baseHql ORDER BY $sortClause" else baseHql

        return sessionOperations.read { session ->
            session.createQuery(hql, entityClass).resultList
        }
    }

    suspend fun executeListQuery(
        prepared: PreparedRepositoryQuery,
        args: List<Any?>,
        request: RepositoryPageRequest,
    ): List<T> {
        val hql = queryOperations.applyDynamicSort(prepared.hql, request.sort)
        return executeWithPaging(hql, args, request.pageSize, request.offset, prepared.lockMode)
    }

    suspend fun executeListAnnotatedQuery(
        prepared: PreparedRepositoryQuery,
        args: List<Any?>,
        request: RepositoryPageRequest,
    ): List<Any> {
        val hql = queryOperations.applyAnnotatedQuerySort(prepared, request.sort)
        val resultClass = queryOperations.annotatedResultClass(prepared)
        return queryOperations.executeSession(prepared.lockMode) { session ->
            val query = queryOperations.createSelectionQuery(
                session,
                hql,
                resultClass,
                prepared.isNativeQuery,
                prepared.lockMode,
            )
            queryOperations.bindAnnotatedParameters(query, prepared, args)
            query.firstResult = request.offset.toHibernateFirstResult()
            query.maxResults = request.pageSize
            query.resultList
        }
    }

    suspend fun executePageQuery(
        prepared: PreparedRepositoryQuery,
        args: List<Any?>,
        request: RepositoryPageRequest,
    ): Any {
        val hql = queryOperations.applyDynamicSort(prepared.hql, request.sort)
        val countHql = checkNotNull(prepared.countHql)
        val content = executeWithPaging(
            hql,
            args,
            runtimeAdapter.pageQueryLimit(request),
            request.offset,
            prepared.lockMode,
        )
        val totalElements = calculateTotalElements(content, request, countHql, args)
        return runtimeAdapter.createPage(content, request, totalElements)
    }

    suspend fun executeSliceQuery(
        prepared: PreparedRepositoryQuery,
        args: List<Any?>,
        request: RepositoryPageRequest,
    ): Any {
        val hql = queryOperations.applyDynamicSort(prepared.hql, request.sort)
        val content = executeWithPaging(hql, args, request.pageSize + 1, request.offset, prepared.lockMode)
        val hasNext = content.size > request.pageSize
        val sliceContent = if (hasNext) content.dropLast(1) else content
        return runtimeAdapter.createSlice(sliceContent, request, hasNext)
    }

    suspend fun executePageAnnotatedQuery(
        prepared: PreparedRepositoryQuery,
        args: List<Any?>,
        request: RepositoryPageRequest,
    ): Any {
        val hql = queryOperations.applyAnnotatedQuerySort(prepared, request.sort)
        val resultClass = queryOperations.annotatedResultClass(prepared)

        val content = queryOperations.executeSession(prepared.lockMode) { session ->
            val query = queryOperations.createSelectionQuery(
                session,
                hql,
                resultClass,
                prepared.isNativeQuery,
                prepared.lockMode,
            )
            queryOperations.bindAnnotatedParameters(query, prepared, args)
            query.firstResult = request.offset.toHibernateFirstResult()
            query.maxResults = runtimeAdapter.pageQueryLimit(request)
            query.resultList
        }

        val totalElements = if (!runtimeAdapter.shouldRequestTotal(request) || shouldSkipCountQuery(content, request)) {
            request.offset + content.size
        } else {
            executeCountAnnotatedQuery(prepared, args)
        }
        return runtimeAdapter.createPage(content, request, totalElements)
    }

    suspend fun executeSliceAnnotatedQuery(
        prepared: PreparedRepositoryQuery,
        args: List<Any?>,
        request: RepositoryPageRequest,
    ): Any {
        val hql = queryOperations.applyAnnotatedQuerySort(prepared, request.sort)
        val resultClass = queryOperations.annotatedResultClass(prepared)

        val content = queryOperations.executeSession(prepared.lockMode) { session ->
            val query = queryOperations.createSelectionQuery(
                session,
                hql,
                resultClass,
                prepared.isNativeQuery,
                prepared.lockMode,
            )
            queryOperations.bindAnnotatedParameters(query, prepared, args)
            query.firstResult = request.offset.toHibernateFirstResult()
            query.maxResults = request.pageSize + 1
            query.resultList
        }

        val hasNext = content.size > request.pageSize
        val sliceContent = if (hasNext) content.dropLast(1) else content
        return runtimeAdapter.createSlice(sliceContent, request, hasNext)
    }

    private suspend fun executeCountAnnotatedQuery(
        prepared: PreparedRepositoryQuery,
        args: List<Any?>,
    ): Long {
        val countHql = checkNotNull(prepared.countHql)
        return sessionOperations.read { session ->
            val query = queryOperations.createSelectionQuery(
                session,
                countHql,
                Long::class.javaObjectType,
                prepared.isNativeQuery,
            )
            queryOperations.bindAnnotatedCountParameters(query, prepared, args)
            query.singleResult
        } ?: 0L
    }

    private suspend fun executeWithPaging(
        hql: String,
        args: List<Any?>,
        limit: Int,
        offset: Long,
        lockMode: LockModeType? = null,
    ): List<T> = queryOperations.executeSession(lockMode) { session ->
        val query = session.createQuery(hql, entityClass)
        args.forEachIndexed { index, arg -> query.setParameter("p$index", arg) }
        query.firstResult = offset.toHibernateFirstResult()
        query.maxResults = limit
        lockMode?.let(query::setLockMode)
        query.resultList
    }

    private suspend fun executeCountForPage(countHql: String, args: List<Any?>): Long =
        sessionOperations.read { session ->
            val query = session.createQuery(countHql, Long::class.javaObjectType)
            args.forEachIndexed { index, arg -> query.setParameter("p$index", arg) }
            query.singleResult
        } ?: 0L

    private suspend fun calculateTotalElements(
        content: List<T>,
        request: RepositoryPageRequest,
        countHql: String,
        args: List<Any?>,
    ): Long = if (!runtimeAdapter.shouldRequestTotal(request) || shouldSkipCountQuery(content, request)) {
        request.offset + content.size
    } else {
        executeCountForPage(countHql, args)
    }

    private fun shouldSkipCountQuery(content: List<*>, request: RepositoryPageRequest): Boolean =
        (content.isNotEmpty() || request.offset == 0L) && content.size < request.pageSize
}

internal fun Long.toHibernateFirstResult(): Int {
    require(this in 0..Int.MAX_VALUE.toLong()) {
        "Page offset $this exceeds Hibernate's supported first-result range 0..${Int.MAX_VALUE}; " +
            "use a smaller page or keyset pagination"
    }
    return toInt()
}
