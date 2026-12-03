package io.clroot.hibernate.reactive

/**
 * Internal hook notified of Hibernate Reactive session lifecycle and transaction execution events.
 *
 * Implementations must be thread-safe and non-blocking because callbacks can execute on Vert.x
 * event-loop threads.
 */
@InternalHrcApi
public interface ReactivePersistenceObserver {
    /** Called when a new `Mutiny.Session` is opened for a session block or standalone operation. */
    public fun onSessionOpened() {}

    /** Called when a previously opened `Mutiny.Session` finishes or fails to initialize. */
    public fun onSessionClosed() {}

    /** Called when a transaction exceeds its configured deadline. */
    public fun onTransactionTimeout() {}

    /** Observes the execution of a [ReactiveTransactionExecutor.transactional] or `readOnly` block. */
    public suspend fun <T> observeTransactionExecution(
        mode: TransactionMode,
        joined: Boolean,
        block: suspend () -> T,
    ): T = block()

    public companion object {
        /** No-op observer used when observability is disabled or absent. */
        public val NOOP: ReactivePersistenceObserver = object : ReactivePersistenceObserver {}
    }
}
