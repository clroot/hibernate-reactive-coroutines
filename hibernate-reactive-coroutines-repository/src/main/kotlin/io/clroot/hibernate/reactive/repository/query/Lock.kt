package io.clroot.hibernate.reactive.repository.query

import jakarta.persistence.LockModeType

/**
 * Configures the JPA [LockModeType] applied when executing a repository query method.
 *
 * Supported on derived `find...` queries and HQL `@Query` select queries (including
 * sorted and paged variants). Write lock modes (`PESSIMISTIC_WRITE`,
 * `PESSIMISTIC_FORCE_INCREMENT`, `OPTIMISTIC_FORCE_INCREMENT`) require a read-write
 * transaction and fail with `ReadOnlyTransactionException` inside read-only transactions.
 *
 * @property value JPA lock mode applied to the query before execution.
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
public annotation class Lock(
    public val value: LockModeType,
)
