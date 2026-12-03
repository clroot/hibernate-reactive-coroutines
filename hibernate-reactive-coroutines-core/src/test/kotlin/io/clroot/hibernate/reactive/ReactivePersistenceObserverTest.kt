package io.clroot.hibernate.reactive

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.smallrye.mutiny.Uni
import io.vertx.core.Vertx
import io.vertx.kotlin.coroutines.dispatcher
import kotlinx.coroutines.withContext
import org.hibernate.reactive.mutiny.Mutiny
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Function

@OptIn(InternalHrcApi::class)
class ReactivePersistenceObserverTest : DescribeSpec({
    describe("ReactivePersistenceObserver") {
        it("balances onSessionOpened and onSessionClosed for ReactiveSessionProvider") {
            val session = mockk<Mutiny.Session>()
            val sessionFactory = mockk<Mutiny.SessionFactory>()
            val observer = RecordingPersistenceObserver()
            val provider = ReactiveSessionProvider(sessionFactory, observer)

            every { sessionFactory.withSession(any<Function<Mutiny.Session, Uni<String>>>()) } answers {
                firstArg<Function<Mutiny.Session, Uni<String>>>().apply(session)
            }
            every { sessionFactory.withTransaction(any<Function<Mutiny.Session, Uni<String>>>()) } answers {
                firstArg<Function<Mutiny.Session, Uni<String>>>().apply(session)
            }

            provider.read { Uni.createFrom().item("ok") } shouldBe "ok"
            observer.opened.get() shouldBe 1
            observer.closed.get() shouldBe 1

            shouldThrow<IllegalStateException> {
                provider.write<String> { throw IllegalStateException("sync failure") }
            }
            observer.opened.get() shouldBe 2
            observer.closed.get() shouldBe 2
        }

        it("does not emit session open/close for reused coroutine contexts") {
            val session = mockk<Mutiny.Session>()
            val sessionFactory = mockk<Mutiny.SessionFactory>()
            val observer = RecordingPersistenceObserver()
            val provider = ReactiveSessionProvider(sessionFactory, observer)

            withContext(ReactiveSessionContext(session, TransactionMode.READ_WRITE)) {
                provider.read { Uni.createFrom().item("reused") } shouldBe "reused"
                provider.write { Uni.createFrom().item("reused-write") } shouldBe "reused-write"
            }

            observer.opened.get() shouldBe 0
            observer.closed.get() shouldBe 0
        }

        it("records joined=false for top-level and joined=true for nested and ambient executions") {
            val vertx = Vertx.vertx()
            try {
                val session = mockk<Mutiny.Session>(relaxed = true)
                val sessionFactory = mockk<Mutiny.SessionFactory>()
                val observer = RecordingPersistenceObserver()

                every { sessionFactory.withTransaction(any<Function<Mutiny.Session, Uni<String>>>()) } answers {
                    val block = firstArg<Function<Mutiny.Session, Uni<String>>>()
                    Uni.createFrom().emitter { emitter ->
                        vertx.orCreateContext.runOnContext {
                            block.apply(session).subscribe().with(
                                { item -> emitter.complete(item) },
                                { error -> emitter.fail(error) },
                            )
                        }
                    }
                }
                every { sessionFactory.withSession(any<Function<Mutiny.Session, Uni<String>>>()) } answers {
                    val block = firstArg<Function<Mutiny.Session, Uni<String>>>()
                    Uni.createFrom().emitter { emitter ->
                        vertx.orCreateContext.runOnContext {
                            block.apply(session).subscribe().with(
                                { item -> emitter.complete(item) },
                                { error -> emitter.fail(error) },
                            )
                        }
                    }
                }

                val executor = ReactiveTransactionExecutor(sessionFactory, null, observer)
                withContext(vertx.orCreateContext.dispatcher()) {
                    executor.transactional {
                        executor.readOnly { "inner" }
                    } shouldBe "inner"
                }

                val ambientExecutor = ReactiveTransactionExecutor(
                    sessionFactory = sessionFactory,
                    ambientTransactionProbe = AmbientTransactionProbe { AmbientTransaction(isReadOnly = false) },
                    observer = observer,
                )
                ambientExecutor.transactional { "ambient" } shouldBe "ambient"

                observer.opened.get() shouldBe 1
                observer.closed.get() shouldBe 1
                observer.executions.shouldContainExactly(
                    TransactionMode.READ_WRITE to false,
                    TransactionMode.READ_ONLY to true,
                    TransactionMode.READ_WRITE to true,
                )
            } finally {
                vertx.close()
            }
        }
    }
})

@OptIn(InternalHrcApi::class)
private class RecordingPersistenceObserver : ReactivePersistenceObserver {
    val opened = AtomicInteger(0)
    val closed = AtomicInteger(0)
    val executions = mutableListOf<Pair<TransactionMode, Boolean>>()

    override fun onSessionOpened() {
        opened.incrementAndGet()
    }

    override fun onSessionClosed() {
        closed.incrementAndGet()
    }

    override suspend fun <T> observeTransactionExecution(
        mode: TransactionMode,
        joined: Boolean,
        block: suspend () -> T,
    ): T {
        executions += mode to joined
        return block()
    }
}
