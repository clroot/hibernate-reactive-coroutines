package io.clroot.hibernate.reactive.spring.boot.observability

import io.clroot.hibernate.reactive.ReactivePersistenceObserver
import io.clroot.hibernate.reactive.TransactionMode
import io.clroot.hibernate.reactive.repository.runtime.RepositoryQueryObserver
import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.observation.Observation
import io.micrometer.observation.ObservationRegistry
import kotlinx.coroutines.TimeoutCancellationException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Micrometer-backed observer recording observations, gauges, and counters for Hibernate Reactive
 * transactions, sessions, and repository queries.
 */
internal class MicrometerHibernateReactiveObserver(
    private val observationRegistry: ObservationRegistry,
    meterRegistry: MeterRegistry? = null,
) : ReactivePersistenceObserver, RepositoryQueryObserver, TransactionManagerObserver {

    internal val openSessions: AtomicInteger = AtomicInteger(0)
    internal val timeoutCount: AtomicLong = AtomicLong(0)

    private val timeoutCounter: Counter? = meterRegistry?.let { registry ->
        Counter.builder(METRIC_TRANSACTION_TIMEOUTS)
            .description("Number of Hibernate Reactive transactions that timed out")
            .register(registry)
    }

    init {
        meterRegistry?.let { registry ->
            Gauge.builder(METRIC_OPEN_SESSIONS, openSessions) { it.get().toDouble() }
                .description("Current number of open Hibernate Reactive sessions")
                .register(registry)
        }
    }

    override fun onSessionOpened() {
        openSessions.incrementAndGet()
    }

    override fun onSessionClosed() {
        openSessions.updateAndGet { current -> if (current > 0) current - 1 else 0 }
    }

    override fun onTransactionTimeout() {
        timeoutCount.incrementAndGet()
        timeoutCounter?.increment()
    }

    @Suppress("TooGenericExceptionCaught")
    override suspend fun <T> observeTransactionExecution(
        mode: TransactionMode,
        joined: Boolean,
        block: suspend () -> T,
    ): T {
        val modeTag = if (mode == TransactionMode.READ_ONLY) "read_only" else "read_write"
        val observation = Observation.createNotStarted(OBSERVATION_SESSION_EXECUTION, observationRegistry)
            .contextualName("hibernate.reactive.$modeTag")
            .lowCardinalityKeyValue("mode", modeTag)
            .lowCardinalityKeyValue("joined", joined.toString())
            .start()

        return try {
            val result = block()
            observation.lowCardinalityKeyValue("outcome", "success")
            result
        } catch (error: TimeoutCancellationException) {
            observation.lowCardinalityKeyValue("outcome", "timeout")
            onTransactionTimeout()
            observation.error(error)
            throw error
        } catch (error: Throwable) {
            observation.lowCardinalityKeyValue("outcome", "error")
            observation.error(error)
            throw error
        } finally {
            observation.stop()
        }
    }

    @Suppress("TooGenericExceptionCaught")
    override suspend fun <T> observeQuery(
        repository: String,
        method: String,
        queryKind: String,
        block: suspend () -> T,
    ): T {
        val observation = Observation.createNotStarted(OBSERVATION_REPOSITORY_QUERY, observationRegistry)
            .contextualName("$repository.$method")
            .lowCardinalityKeyValue("repository", repository)
            .lowCardinalityKeyValue("method", method)
            .lowCardinalityKeyValue("kind", queryKind)
            .start()

        return try {
            val result = block()
            observation.lowCardinalityKeyValue("outcome", "success")
            result
        } catch (error: Throwable) {
            observation.lowCardinalityKeyValue("outcome", "error")
            observation.error(error)
            throw error
        } finally {
            observation.stop()
        }
    }

    override fun beginPhase(readOnly: Boolean): TransactionPhaseHandle {
        val observation = Observation.createNotStarted(OBSERVATION_TX_BEGIN, observationRegistry)
            .lowCardinalityKeyValue("read_only", readOnly.toString())
            .start()
        return ObservationPhaseHandle(observation, successOutcome = "success", timedOut = false)
    }

    override fun commitPhase(): TransactionCommitHandle {
        val observation = Observation.createNotStarted(OBSERVATION_TX_COMMIT, observationRegistry)
            .start()
        return ObservationCommitHandle(observation)
    }

    override fun rollbackPhase(
        cause: String,
        timedOut: Boolean,
    ): TransactionPhaseHandle {
        val observation = Observation.createNotStarted(OBSERVATION_TX_ROLLBACK, observationRegistry)
            .lowCardinalityKeyValue("rollback_cause", cause)
            .lowCardinalityKeyValue("timed_out", timedOut.toString())
            .start()
        return ObservationPhaseHandle(observation, successOutcome = "rolled_back", timedOut = timedOut)
    }

    private class ObservationPhaseHandle(
        private val observation: Observation,
        private val successOutcome: String,
        private val timedOut: Boolean,
    ) : TransactionPhaseHandle {
        private val completed = AtomicBoolean(false)

        override fun onSuccess() {
            if (completed.compareAndSet(false, true)) {
                observation.lowCardinalityKeyValue("outcome", successOutcome)
                if (timedOut) {
                    observation.event(Observation.Event.of(EVENT_TIMEOUT))
                }
                observation.stop()
            }
        }

        override fun onError(error: Throwable) {
            if (completed.compareAndSet(false, true)) {
                observation.lowCardinalityKeyValue("outcome", "error")
                observation.error(error)
                observation.stop()
            }
        }

        override fun onCancel() {
            if (completed.compareAndSet(false, true)) {
                observation.lowCardinalityKeyValue("outcome", "cancelled")
                observation.stop()
            }
        }
    }

    private class ObservationCommitHandle(
        private val observation: Observation,
    ) : TransactionCommitHandle {
        private val completed = AtomicBoolean(false)

        override fun onCommitted() {
            if (completed.compareAndSet(false, true)) {
                observation
                    .lowCardinalityKeyValue("outcome", "committed")
                    .lowCardinalityKeyValue("rollback_cause", "none")
                    .lowCardinalityKeyValue("timed_out", "false")
                    .stop()
            }
        }

        override fun onRolledBack(
            cause: String,
            timedOut: Boolean,
            error: Throwable?,
        ) {
            if (completed.compareAndSet(false, true)) {
                observation
                    .lowCardinalityKeyValue("outcome", "rolled_back")
                    .lowCardinalityKeyValue("rollback_cause", cause)
                    .lowCardinalityKeyValue("timed_out", timedOut.toString())
                error?.let(observation::error)
                if (timedOut) {
                    observation.event(Observation.Event.of(EVENT_TIMEOUT))
                }
                observation.stop()
            }
        }

        override fun onError(
            cause: String,
            timedOut: Boolean,
            error: Throwable,
        ) {
            if (completed.compareAndSet(false, true)) {
                observation
                    .lowCardinalityKeyValue("outcome", "error")
                    .lowCardinalityKeyValue("rollback_cause", cause)
                    .lowCardinalityKeyValue("timed_out", timedOut.toString())
                    .error(error)
                observation.stop()
            }
        }

        override fun onCancel() {
            if (completed.compareAndSet(false, true)) {
                observation
                    .lowCardinalityKeyValue("outcome", "cancelled")
                    .lowCardinalityKeyValue("rollback_cause", "none")
                    .lowCardinalityKeyValue("timed_out", "false")
                    .stop()
            }
        }
    }

    companion object {
        const val OBSERVATION_TX_BEGIN = "hibernate.reactive.transaction.begin"
        const val OBSERVATION_TX_COMMIT = "hibernate.reactive.transaction.commit"
        const val OBSERVATION_TX_ROLLBACK = "hibernate.reactive.transaction.rollback"
        const val OBSERVATION_SESSION_EXECUTION = "hibernate.reactive.session.execution"
        const val OBSERVATION_REPOSITORY_QUERY = "hibernate.reactive.repository.query"
        const val METRIC_OPEN_SESSIONS = "hibernate.reactive.sessions.open"
        const val METRIC_TRANSACTION_TIMEOUTS = "hibernate.reactive.transaction.timeouts"
        const val EVENT_TIMEOUT = "timeout"
    }
}
