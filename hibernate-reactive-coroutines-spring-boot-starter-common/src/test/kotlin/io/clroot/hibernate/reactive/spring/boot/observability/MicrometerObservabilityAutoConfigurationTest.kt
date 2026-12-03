package io.clroot.hibernate.reactive.spring.boot.observability

import io.clroot.hibernate.reactive.ReactivePersistenceObserver
import io.clroot.hibernate.reactive.TransactionMode
import io.clroot.hibernate.reactive.repository.runtime.RepositoryQueryObserver
import io.clroot.hibernate.reactive.spring.boot.autoconfigure.HibernateReactiveAutoConfiguration
import io.clroot.hibernate.reactive.spring.boot.autoconfigure.HibernateReactiveRepositoryAutoConfiguration
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.micrometer.observation.ObservationRegistry
import io.micrometer.observation.tck.TestObservationRegistry
import io.micrometer.observation.tck.TestObservationRegistryAssert
import io.mockk.mockk
import kotlinx.coroutines.withTimeout
import org.hibernate.reactive.mutiny.Mutiny
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.boot.autoconfigure.AutoConfigurationPackages
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.FilteredClassLoader
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import kotlin.time.Duration.Companion.milliseconds

class MicrometerObservabilityAutoConfigurationTest : DescribeSpec({
    describe("HibernateReactiveObservabilityAutoConfiguration") {
        it("registers Micrometer observer and session gauge when ObservationRegistry and MeterRegistry exist") {
            ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(HibernateReactiveObservabilityAutoConfiguration::class.java))
                .withBean(ObservationRegistry::class.java, { TestObservationRegistry.create() })
                .withBean(MeterRegistry::class.java, { SimpleMeterRegistry() })
                .run { context ->
                    context.startupFailure shouldBe null
                    context.getBeanNamesForType(ReactivePersistenceObserver::class.java).toList() shouldContainExactly
                        listOf("micrometerHibernateReactiveObserver")
                    context.getBeanNamesForType(RepositoryQueryObserver::class.java).toList() shouldContainExactly
                        listOf("micrometerHibernateReactiveObserver")
                    context.getBeanNamesForType(TransactionManagerObserver::class.java).toList() shouldContainExactly
                        listOf("micrometerHibernateReactiveObserver")

                    val meterRegistry = context.getBean(MeterRegistry::class.java)
                    meterRegistry.find(
                        MicrometerHibernateReactiveObserver.METRIC_OPEN_SESSIONS,
                    ).gauge().shouldNotBeNull()
                    meterRegistry.find(MicrometerHibernateReactiveObserver.METRIC_TRANSACTION_TIMEOUTS).counter()
                        .shouldNotBeNull()
                }
        }

        it("backs off when observability is disabled via property") {
            ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(HibernateReactiveObservabilityAutoConfiguration::class.java))
                .withBean(ObservationRegistry::class.java, { TestObservationRegistry.create() })
                .withBean(MeterRegistry::class.java, { SimpleMeterRegistry() })
                .withPropertyValues("spring.jpa.properties.hibernate.reactive.observability.enabled=false")
                .run { context ->
                    context.startupFailure shouldBe null
                    context.getBeanNamesForType(ReactivePersistenceObserver::class.java).toList().shouldBeEmpty()
                }
        }

        it("backs off when no ObservationRegistry bean is present") {
            ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(HibernateReactiveObservabilityAutoConfiguration::class.java))
                .run { context ->
                    context.startupFailure shouldBe null
                    context.getBeanNamesForType(ReactivePersistenceObserver::class.java).toList().shouldBeEmpty()
                }
        }

        it("loads starter auto-configurations cleanly when Micrometer is not on the classpath") {
            ApplicationContextRunner()
                .withClassLoader(FilteredClassLoader("io.micrometer"))
                .withConfiguration(
                    AutoConfigurations.of(
                        HibernateReactiveObservabilityAutoConfiguration::class.java,
                        HibernateReactiveAutoConfiguration::class.java,
                        HibernateReactiveRepositoryAutoConfiguration::class.java,
                    ),
                )
                .withInitializer { context ->
                    AutoConfigurationPackages.register(
                        context.beanFactory as BeanDefinitionRegistry,
                        "io.clroot.hibernate.reactive.spring.boot.observability",
                    )
                }
                .withBean("userSessionFactory", Mutiny.SessionFactory::class.java, {
                    mockk<Mutiny.SessionFactory>(relaxed = true)
                })
                .run { context ->
                    context.startupFailure shouldBe null
                    context.getBeanNamesForType(ReactivePersistenceObserver::class.java).toList().shouldBeEmpty()
                }
        }
    }

    describe("MicrometerHibernateReactiveObserver") {
        it("tracks open sessions gauge and never drops below zero") {
            val observationRegistry = TestObservationRegistry.create()
            val meterRegistry = SimpleMeterRegistry()
            val observer = MicrometerHibernateReactiveObserver(observationRegistry, meterRegistry)

            val gauge = meterRegistry.find(MicrometerHibernateReactiveObserver.METRIC_OPEN_SESSIONS).gauge()
                .shouldNotBeNull()
            gauge.value() shouldBe 0.0

            observer.onSessionOpened()
            observer.onSessionOpened()
            gauge.value() shouldBe 2.0

            observer.onSessionClosed()
            observer.onSessionClosed()
            observer.onSessionClosed()
            gauge.value() shouldBe 0.0
        }

        it("records begin, commit, and rollback phases with tags and events") {
            val observationRegistry = TestObservationRegistry.create()
            val meterRegistry = SimpleMeterRegistry()
            val observer = MicrometerHibernateReactiveObserver(observationRegistry, meterRegistry)

            observer.beginPhase(readOnly = true).onSuccess()
            observer.beginPhase(readOnly = false).onError(IllegalStateException("begin failed"))
            observer.beginPhase(readOnly = false).onCancel()

            observer.commitPhase().onCommitted()
            observer.commitPhase().onRolledBack("timeout", timedOut = true, error = RuntimeException("timed out"))
            observer.commitPhase().onError("commit_error", timedOut = false, error = RuntimeException("commit failed"))
            observer.commitPhase().onCancel()

            observer.rollbackPhase("application_error", timedOut = false).onSuccess()
            observer.rollbackPhase("timeout", timedOut = true).onSuccess()
            observer.rollbackPhase("application_error", timedOut = false).onError(RuntimeException("rb failed"))
            observer.rollbackPhase("application_error", timedOut = false).onCancel()

            TestObservationRegistryAssert.assertThat(observationRegistry)
                .hasNumberOfObservationsWithNameEqualTo(MicrometerHibernateReactiveObserver.OBSERVATION_TX_BEGIN, 3)
                .hasNumberOfObservationsWithNameEqualTo(MicrometerHibernateReactiveObserver.OBSERVATION_TX_COMMIT, 4)
                .hasNumberOfObservationsWithNameEqualTo(MicrometerHibernateReactiveObserver.OBSERVATION_TX_ROLLBACK, 4)
                .hasAnObservationWithAKeyValue("read_only", "true")
                .hasAnObservationWithAKeyValue("outcome", "committed")
                .hasAnObservationWithAKeyValue("rollback_cause", "timeout")
                .hasAnObservationWithAKeyValue("timed_out", "true")
                .hasAnObservationWithAKeyValue("rollback_cause", "commit_error")
                .hasAnObservationWithAKeyValue("outcome", "cancelled")
        }

        it("records session execution timeout and increments timeout counter once") {
            val observationRegistry = TestObservationRegistry.create()
            val meterRegistry = SimpleMeterRegistry()
            val observer = MicrometerHibernateReactiveObserver(observationRegistry, meterRegistry)

            shouldThrow<kotlinx.coroutines.TimeoutCancellationException> {
                observer.observeTransactionExecution(TransactionMode.READ_WRITE, joined = false) {
                    withTimeout(1.milliseconds) {
                        kotlinx.coroutines.delay(50.milliseconds)
                    }
                }
            }

            shouldThrow<IllegalStateException> {
                observer.observeQuery("UserRepository", "findById", "crud") {
                    throw IllegalStateException("query boom")
                }
            }

            observer.timeoutCount.get() shouldBe 1L
            meterRegistry.find(MicrometerHibernateReactiveObserver.METRIC_TRANSACTION_TIMEOUTS)
                .counter()
                .shouldNotBeNull()
                .count() shouldBe 1.0

            TestObservationRegistryAssert.assertThat(observationRegistry)
                .hasObservationWithNameEqualTo(MicrometerHibernateReactiveObserver.OBSERVATION_SESSION_EXECUTION)
                .that()
                .hasLowCardinalityKeyValue("mode", "read_write")
                .hasLowCardinalityKeyValue("joined", "false")
                .hasLowCardinalityKeyValue("outcome", "timeout")

            TestObservationRegistryAssert.assertThat(observationRegistry)
                .hasObservationWithNameEqualTo(MicrometerHibernateReactiveObserver.OBSERVATION_REPOSITORY_QUERY)
                .that()
                .hasLowCardinalityKeyValue("repository", "UserRepository")
                .hasLowCardinalityKeyValue("method", "findById")
                .hasLowCardinalityKeyValue("kind", "crud")
                .hasLowCardinalityKeyValue("outcome", "error")
        }
    }
})
