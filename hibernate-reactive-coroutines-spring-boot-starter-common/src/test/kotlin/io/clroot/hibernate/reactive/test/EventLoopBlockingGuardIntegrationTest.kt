package io.clroot.hibernate.reactive.test

import io.clroot.hibernate.reactive.ReactiveTransactionExecutor
import io.clroot.hibernate.reactive.spring.boot.transaction.TransactionalAwareSessionProvider
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.smallrye.mutiny.Uni
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.reactor.awaitSingle
import kotlinx.coroutines.reactor.awaitSingleOrNull
import kotlinx.coroutines.reactor.mono
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import reactor.core.publisher.Mono
import reactor.core.scheduler.Schedulers

@SpringBootTest(
    classes = [TestApplication::class, EventLoopBlockingGuardIntegrationTest.GuardTestConfig::class],
)
class EventLoopBlockingGuardIntegrationTest : IntegrationTestBase() {
    @TestConfiguration(proxyBeanMethods = false)
    class GuardTestConfig {
        @Bean
        fun guardTestService(sessionProvider: TransactionalAwareSessionProvider): GuardTestService =
            GuardTestService(sessionProvider)
    }

    @Service
    class GuardTestService(
        private val sessionProvider: TransactionalAwareSessionProvider,
    ) {
        @Transactional
        suspend fun assertBlockingRejectedInWriteSessionCallback() {
            sessionProvider.read {
                shouldThrow<IllegalStateException> {
                    Uni.createFrom().item(1).await().indefinitely()
                }
                shouldThrow<IllegalStateException> {
                    Mono.defer { Mono.just(1) }.block()
                }
                Uni.createFrom().voidItem()
            }
        }

        @Transactional(readOnly = true)
        suspend fun assertBlockingRejectedInReadOnlySessionCallback() {
            sessionProvider.read {
                shouldThrow<IllegalStateException> {
                    Uni.createFrom().item(1).await().indefinitely()
                }
                shouldThrow<IllegalStateException> {
                    Mono.defer { Mono.just(1) }.block()
                }
                Uni.createFrom().voidItem()
            }
        }

        @Transactional
        suspend fun assertBlockingRejectedOnCallerEventLoop() {
            shouldThrow<IllegalStateException> {
                Uni.createFrom().item(1).await().indefinitely()
            }
            shouldThrow<IllegalStateException> {
                Mono.defer { Mono.just(1) }.block()
            }
        }
    }

    @Autowired
    private lateinit var tx: ReactiveTransactionExecutor

    @Autowired
    private lateinit var guardTestService: GuardTestService

    init {
        describe("event-loop blocking guards in Spring Boot") {
            it("rejects Mutiny await and Reactor block inside tx.transactional and tx.readOnly") {
                tx.transactional {
                    shouldThrow<IllegalStateException> {
                        Uni.createFrom().item(1).await().indefinitely()
                    }
                    shouldThrow<IllegalStateException> {
                        Mono.defer { Mono.just(1) }.block()
                    }
                }

                tx.readOnly {
                    shouldThrow<IllegalStateException> {
                        Uni.createFrom().item(1).await().indefinitely()
                    }
                    shouldThrow<IllegalStateException> {
                        Mono.defer { Mono.just(1) }.block()
                    }
                }
            }

            it(
                "rejects Mutiny await and Reactor block inside @Transactional session callbacks and caller event loops",
            ) {
                guardTestService.assertBlockingRejectedInWriteSessionCallback()
                guardTestService.assertBlockingRejectedInReadOnlySessionCallback()

                Mono.defer {
                    mono(Dispatchers.Unconfined) {
                        guardTestService.assertBlockingRejectedOnCallerEventLoop()
                    }
                }
                    .subscribeOn(Schedulers.parallel())
                    .awaitSingleOrNull()
            }

            it("rejects Mutiny await on non-Vert.x Reactor NonBlocking threads") {
                val caught = Mono.fromCallable {
                    runCatching {
                        Uni.createFrom().item(1).await().indefinitely()
                    }.exceptionOrNull()
                }
                    .subscribeOn(Schedulers.parallel())
                    .awaitSingle()

                (caught is IllegalStateException) shouldBe true
            }
        }
    }
}
