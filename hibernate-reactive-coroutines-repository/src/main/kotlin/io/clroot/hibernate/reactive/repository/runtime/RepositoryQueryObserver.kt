package io.clroot.hibernate.reactive.repository.runtime

import io.clroot.hibernate.reactive.InternalHrcApi

/**
 * Internal hook notified when a repository query method executes.
 */
@InternalHrcApi
public interface RepositoryQueryObserver {
    /**
     * Observes execution of a repository method.
     *
     * @param repository Simple name of the repository interface.
     * @param method Repository method name.
     * @param queryKind Query category (`crud`, `derived`, `annotated`, or `pagination`).
     */
    public suspend fun <T> observeQuery(
        repository: String,
        method: String,
        queryKind: String,
        block: suspend () -> T,
    ): T = block()

    public companion object {
        /** No-op observer used when query observation is disabled or absent. */
        public val NOOP: RepositoryQueryObserver = object : RepositoryQueryObserver {}
    }
}
