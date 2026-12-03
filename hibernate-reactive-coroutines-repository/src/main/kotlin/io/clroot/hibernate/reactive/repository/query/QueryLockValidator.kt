package io.clroot.hibernate.reactive.repository.query

import io.clroot.hibernate.reactive.InternalHrcApi
import io.clroot.hibernate.reactive.repository.query.derived.QuerySubject
import jakarta.persistence.LockModeType
import java.lang.reflect.Method

/** Validates and extracts `@Lock` metadata for repository query parsers. */
@InternalHrcApi
public object QueryLockValidator {
    /**
     * Extracts `@Lock` from an annotated `@Query` method and rejects incompatible
     * combinations such as `@Modifying` or native queries.
     */
    public fun extractForAnnotatedQuery(
        method: Method,
        isModifying: Boolean,
        isNativeQuery: Boolean,
    ): LockModeType? {
        val lockMode = method.getAnnotation(Lock::class.java)?.value ?: return null
        if (isModifying) {
            throw IllegalStateException("@Lock cannot be combined with @Modifying on '${method.name}'")
        }
        if (isNativeQuery) {
            throw IllegalStateException("@Lock is not supported on native @Query method '${method.name}'")
        }
        return lockMode
    }

    /**
     * Extracts `@Lock` from a derived query method and rejects non-`FIND` subjects
     * (`exists`, `count`, and `delete`).
     */
    public fun extractForDerivedQuery(
        method: Method,
        subject: QuerySubject,
    ): LockModeType? {
        val lockMode = method.getAnnotation(Lock::class.java)?.value ?: return null
        if (subject != QuerySubject.FIND) {
            throw IllegalStateException("@Lock is only supported on find queries, not '${method.name}'")
        }
        return lockMode
    }
}
