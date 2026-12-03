package io.clroot.hibernate.reactive.spring.boot.observability

/**
 * Micrometer-free observer contract for [io.clroot.hibernate.reactive.spring.boot.transaction.HibernateReactiveTransactionManager].
 */
internal interface TransactionManagerObserver {
    fun beginPhase(readOnly: Boolean): TransactionPhaseHandle

    fun commitPhase(): TransactionCommitHandle

    fun rollbackPhase(
        cause: String,
        timedOut: Boolean,
    ): TransactionPhaseHandle

    companion object {
        val NOOP: TransactionManagerObserver = NoopTransactionManagerObserver
    }
}

internal interface TransactionPhaseHandle {
    fun onSuccess()

    fun onError(error: Throwable)

    fun onCancel()
}

internal interface TransactionCommitHandle {
    fun onCommitted()

    fun onRolledBack(
        cause: String,
        timedOut: Boolean,
        error: Throwable? = null,
    )

    fun onError(
        cause: String,
        timedOut: Boolean,
        error: Throwable,
    )

    fun onCancel()
}

private object NoopTransactionPhaseHandle : TransactionPhaseHandle {
    override fun onSuccess() = Unit

    override fun onError(error: Throwable) = Unit

    override fun onCancel() = Unit
}

private object NoopTransactionCommitHandle : TransactionCommitHandle {
    override fun onCommitted() = Unit

    override fun onRolledBack(
        cause: String,
        timedOut: Boolean,
        error: Throwable?,
    ) = Unit

    override fun onError(
        cause: String,
        timedOut: Boolean,
        error: Throwable,
    ) = Unit

    override fun onCancel() = Unit
}

private object NoopTransactionManagerObserver : TransactionManagerObserver {
    override fun beginPhase(readOnly: Boolean): TransactionPhaseHandle = NoopTransactionPhaseHandle

    override fun commitPhase(): TransactionCommitHandle = NoopTransactionCommitHandle

    override fun rollbackPhase(
        cause: String,
        timedOut: Boolean,
    ): TransactionPhaseHandle = NoopTransactionPhaseHandle
}
