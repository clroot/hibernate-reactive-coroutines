package io.clroot.hibernate.reactive.test

import io.clroot.hibernate.reactive.ReactiveTransactionExecutor
import io.clroot.hibernate.reactive.spring.boot.observability.MicrometerHibernateReactiveObserver
import io.clroot.hibernate.reactive.test.entity.TestEntity
import io.clroot.hibernate.reactive.test.repository.TestEntityRepository
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.micrometer.core.instrument.observation.DefaultMeterObservationHandler
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.micrometer.observation.tck.TestObservationRegistry
import io.micrometer.observation.tck.TestObservationRegistryAssert
import kotlinx.coroutines.delay
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@SpringBootTest(
    classes = [
        TestApplication::class,
        ObservabilityIntegrationTest.ObservabilityTestConfig::class,
        ObservabilityIntegrationTest.ObservedService::class,
    ],
)
class ObservabilityIntegrationTest : IntegrationTestBase() {

    @TestConfiguration(proxyBeanMethods = false)
    class ObservabilityTestConfig {
        @Bean
        fun meterRegistry(): SimpleMeterRegistry = SimpleMeterRegistry()

        @Bean
        fun observationRegistry(meterRegistry: SimpleMeterRegistry): TestObservationRegistry =
            TestObservationRegistry.create().apply {
                observationConfig().observationHandler(DefaultMeterObservationHandler(meterRegistry))
            }
    }

    @Service
    class ObservedService(
        private val repository: TestEntityRepository,
        private val tx: ReactiveTransactionExecutor,
    ) {
        @Transactional
        suspend fun saveWithTransactional(name: String, value: Int): TestEntity =
            repository.save(TestEntity(name = name, value = value))

        @Transactional
        suspend fun saveAndRollback(name: String): TestEntity {
            repository.save(TestEntity(name = name, value = 1))
            error("intentional rollback")
        }

        @Transactional(timeout = 1)
        suspend fun timeoutBeforeQuery(name: String) {
            delay(1_150)
            repository.save(TestEntity(name = name, value = 1))
        }

        @Transactional(readOnly = true)
        suspend fun queryInTransactional(name: String): TestEntity? {
            tx.readOnly { repository.findByName(name) }
            repository.findByNameAndValueWithQuery(name, 42)
            return repository.findAll(PageRequest.of(0, 5)).content.firstOrNull()
        }
    }

    @Autowired
    private lateinit var service: ObservedService

    @Autowired
    private lateinit var tx: ReactiveTransactionExecutor

    @Autowired
    private lateinit var repository: TestEntityRepository

    @Autowired
    private lateinit var observationRegistry: TestObservationRegistry

    @Autowired
    private lateinit var meterRegistry: SimpleMeterRegistry

    init {
        beforeEach {
            observationRegistry.clear()
        }

        describe("Micrometer observability integration") {
            it("observes @Transactional commits, repository queries, and returns open sessions gauge to zero") {
                service.saveWithTransactional("obs-commit", 42)
                service.queryInTransactional("obs-commit")?.name shouldBe "obs-commit"

                tx.transactional {
                    repository.findByName("obs-commit")?.name shouldBe "obs-commit"
                }

                TestObservationRegistryAssert.assertThat(observationRegistry)
                    .hasAnObservation { ctx ->
                        ctx.hasNameEqualTo(MicrometerHibernateReactiveObserver.OBSERVATION_TX_BEGIN)
                            .hasLowCardinalityKeyValue("read_only", "false")
                            .hasLowCardinalityKeyValue("outcome", "success")
                    }
                    .hasAnObservation { ctx ->
                        ctx.hasNameEqualTo(MicrometerHibernateReactiveObserver.OBSERVATION_TX_COMMIT)
                            .hasLowCardinalityKeyValue("outcome", "committed")
                            .hasLowCardinalityKeyValue("rollback_cause", "none")
                    }
                    .hasAnObservation { ctx ->
                        ctx.hasNameEqualTo(MicrometerHibernateReactiveObserver.OBSERVATION_REPOSITORY_QUERY)
                            .hasLowCardinalityKeyValue("repository", "TestEntityRepository")
                            .hasLowCardinalityKeyValue("method", "save")
                            .hasLowCardinalityKeyValue("kind", "crud")
                            .hasLowCardinalityKeyValue("outcome", "success")
                    }
                    .hasAnObservation { ctx ->
                        ctx.hasNameEqualTo(MicrometerHibernateReactiveObserver.OBSERVATION_REPOSITORY_QUERY)
                            .hasLowCardinalityKeyValue("method", "findByName")
                            .hasLowCardinalityKeyValue("kind", "derived")
                    }
                    .hasAnObservation { ctx ->
                        ctx.hasNameEqualTo(MicrometerHibernateReactiveObserver.OBSERVATION_REPOSITORY_QUERY)
                            .hasLowCardinalityKeyValue("method", "findByNameAndValueWithQuery")
                            .hasLowCardinalityKeyValue("kind", "annotated")
                    }
                    .hasAnObservation { ctx ->
                        ctx.hasNameEqualTo(MicrometerHibernateReactiveObserver.OBSERVATION_REPOSITORY_QUERY)
                            .hasLowCardinalityKeyValue("method", "findAll")
                            .hasLowCardinalityKeyValue("kind", "pagination")
                    }
                    .hasAnObservation { ctx ->
                        ctx.hasNameEqualTo(MicrometerHibernateReactiveObserver.OBSERVATION_SESSION_EXECUTION)
                            .hasLowCardinalityKeyValue("mode", "read_only")
                            .hasLowCardinalityKeyValue("joined", "true")
                            .hasLowCardinalityKeyValue("outcome", "success")
                    }
                    .hasAnObservation { ctx ->
                        ctx.hasNameEqualTo(MicrometerHibernateReactiveObserver.OBSERVATION_SESSION_EXECUTION)
                            .hasLowCardinalityKeyValue("mode", "read_write")
                            .hasLowCardinalityKeyValue("joined", "false")
                            .hasLowCardinalityKeyValue("outcome", "success")
                    }

                meterRegistry.find(MicrometerHibernateReactiveObserver.METRIC_OPEN_SESSIONS)
                    .gauge()
                    .shouldNotBeNull()
                    .value() shouldBe 0.0

                meterRegistry.find(MicrometerHibernateReactiveObserver.OBSERVATION_REPOSITORY_QUERY)
                    .timer()
                    .shouldNotBeNull()
            }

            it("observes application rollbacks and transaction timeouts without leaking open sessions") {
                val beforeTimeouts = meterRegistry
                    .find(MicrometerHibernateReactiveObserver.METRIC_TRANSACTION_TIMEOUTS)
                    .counter()
                    .shouldNotBeNull()
                    .count()

                shouldThrow<IllegalStateException> {
                    service.saveAndRollback("obs-rollback")
                }

                shouldThrow<Exception> {
                    service.timeoutBeforeQuery("obs-timeout")
                }

                TestObservationRegistryAssert.assertThat(observationRegistry)
                    .hasAnObservation { ctx ->
                        ctx.hasNameEqualTo(MicrometerHibernateReactiveObserver.OBSERVATION_TX_ROLLBACK)
                            .hasLowCardinalityKeyValue("rollback_cause", "application_error")
                            .hasLowCardinalityKeyValue("timed_out", "false")
                    }
                    .hasAnObservation { ctx ->
                        ctx.hasNameEqualTo(MicrometerHibernateReactiveObserver.OBSERVATION_TX_ROLLBACK)
                            .hasLowCardinalityKeyValue("rollback_cause", "timeout")
                            .hasLowCardinalityKeyValue("timed_out", "true")
                    }

                val afterTimeouts = meterRegistry
                    .find(MicrometerHibernateReactiveObserver.METRIC_TRANSACTION_TIMEOUTS)
                    .counter()
                    .shouldNotBeNull()
                    .count()
                (afterTimeouts - beforeTimeouts) shouldBe 1.0

                meterRegistry.find(MicrometerHibernateReactiveObserver.METRIC_OPEN_SESSIONS)
                    .gauge()
                    .shouldNotBeNull()
                    .value() shouldBe 0.0
            }
        }
    }
}
