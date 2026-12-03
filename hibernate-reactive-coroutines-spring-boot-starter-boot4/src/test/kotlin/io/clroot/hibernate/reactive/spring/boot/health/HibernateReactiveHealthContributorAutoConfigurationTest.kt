package io.clroot.hibernate.reactive.spring.boot.health

import io.clroot.hibernate.reactive.spring.boot.autoconfigure.HibernateReactiveAutoConfiguration
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.smallrye.mutiny.Uni
import org.hibernate.reactive.mutiny.Mutiny
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.health.contributor.Health
import org.springframework.boot.health.contributor.ReactiveHealthIndicator
import org.springframework.boot.health.contributor.Status
import org.springframework.boot.test.context.FilteredClassLoader
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import reactor.core.publisher.Mono
import java.util.function.Function

class HibernateReactiveHealthContributorAutoConfigurationTest : DescribeSpec({
    describe("HibernateReactiveHealthContributorAutoConfiguration (Boot 4)") {
        it("registers hibernateReactiveHealthIndicator and reports UP with details") {
            val session = mockk<Mutiny.Session>()
            val query = mockk<Mutiny.SelectionQuery<Any>>()
            val sessionFactory = mockk<Mutiny.SessionFactory>(relaxed = true)
            every { session.createNativeQuery("SELECT 1", Any::class.java) } returns query
            every { query.singleResultOrNull } returns Uni.createFrom().item(1)
            every { sessionFactory.withSession(any<Function<Mutiny.Session, Uni<Any>>>()) } answers {
                firstArg<Function<Mutiny.Session, Uni<Any>>>().apply(session)
            }

            ApplicationContextRunner()
                .withConfiguration(
                    AutoConfigurations.of(HibernateReactiveHealthContributorAutoConfiguration::class.java),
                )
                .withBean(Mutiny.SessionFactory::class.java, { sessionFactory })
                .run { context ->
                    context.startupFailure shouldBe null
                    context.getBeanNamesForType(ReactiveHealthIndicator::class.java).toList() shouldContainExactly
                        listOf("hibernateReactiveHealthIndicator")

                    val health = context.getBean(
                        "hibernateReactiveHealthIndicator",
                        ReactiveHealthIndicator::class.java,
                    )
                        .health()
                        .block()
                        .shouldNotBeNull()
                    health.status shouldBe Status.UP
                    health.details["validationQuery"] shouldBe "SELECT 1"
                }
        }

        it("reports DOWN when the validation query fails and respects custom validationQuery") {
            val session = mockk<Mutiny.Session>()
            val query = mockk<Mutiny.SelectionQuery<Any>>()
            val sessionFactory = mockk<Mutiny.SessionFactory>(relaxed = true)
            every { session.createNativeQuery("SELECT 42", Any::class.java) } returns query
            every { query.singleResultOrNull } returns
                Uni.createFrom().failure(IllegalStateException("connection refused"))
            every { sessionFactory.withSession(any<Function<Mutiny.Session, Uni<Any>>>()) } answers {
                firstArg<Function<Mutiny.Session, Uni<Any>>>().apply(session)
            }

            ApplicationContextRunner()
                .withConfiguration(
                    AutoConfigurations.of(HibernateReactiveHealthContributorAutoConfiguration::class.java),
                )
                .withBean(Mutiny.SessionFactory::class.java, { sessionFactory })
                .withPropertyValues(
                    "spring.jpa.properties.hibernate.reactive.health.validation-query=SELECT 42",
                    "spring.jpa.properties.hibernate.reactive.health.timeout=2s",
                )
                .run { context ->
                    val health = context.getBean(
                        "hibernateReactiveHealthIndicator",
                        ReactiveHealthIndicator::class.java,
                    )
                        .health()
                        .block()
                        .shouldNotBeNull()
                    health.status shouldBe Status.DOWN
                }
        }

        it("backs off when management.health.hibernateReactive.enabled=false") {
            ApplicationContextRunner()
                .withConfiguration(
                    AutoConfigurations.of(HibernateReactiveHealthContributorAutoConfiguration::class.java),
                )
                .withBean(Mutiny.SessionFactory::class.java, { mockk<Mutiny.SessionFactory>(relaxed = true) })
                .withPropertyValues("management.health.hibernateReactive.enabled=false")
                .run { context ->
                    context.startupFailure shouldBe null
                    context.getBeanNamesForType(ReactiveHealthIndicator::class.java).toList().shouldBeEmpty()
                }
        }

        it("backs off when no Mutiny.SessionFactory bean exists or a custom indicator is provided") {
            ApplicationContextRunner()
                .withConfiguration(
                    AutoConfigurations.of(HibernateReactiveHealthContributorAutoConfiguration::class.java),
                )
                .run { context ->
                    context.startupFailure shouldBe null
                    context.getBeanNamesForType(ReactiveHealthIndicator::class.java).toList().shouldBeEmpty()
                }

            val custom = ReactiveHealthIndicator { Mono.just(Health.up().build()) }
            ApplicationContextRunner()
                .withConfiguration(
                    AutoConfigurations.of(HibernateReactiveHealthContributorAutoConfiguration::class.java),
                )
                .withBean(Mutiny.SessionFactory::class.java, { mockk<Mutiny.SessionFactory>(relaxed = true) })
                .withBean("hibernateReactiveHealthIndicator", ReactiveHealthIndicator::class.java, { custom })
                .run { context ->
                    context.getBean("hibernateReactiveHealthIndicator") shouldBe custom
                }
        }

        it("loads core auto-configuration cleanly when spring-boot-health is absent from the classpath") {
            ApplicationContextRunner()
                .withClassLoader(FilteredClassLoader("org.springframework.boot.health"))
                .withConfiguration(
                    AutoConfigurations.of(
                        HibernateReactiveHealthContributorAutoConfiguration::class.java,
                        HibernateReactiveAutoConfiguration::class.java,
                    ),
                )
                .withBean("userSessionFactory", Mutiny.SessionFactory::class.java, {
                    mockk<Mutiny.SessionFactory>(relaxed = true)
                })
                .run { context ->
                    context.startupFailure shouldBe null
                    context.containsBean("hibernateReactiveHealthIndicator") shouldBe false
                }
        }
    }
})
