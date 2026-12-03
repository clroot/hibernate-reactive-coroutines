package io.clroot.hibernate.reactive.spring.boot.autoconfigure

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import liquibase.integration.spring.SpringLiquibase
import org.hibernate.SessionFactory
import org.hibernate.reactive.mutiny.Mutiny
import org.springframework.beans.factory.support.DefaultListableBeanFactory
import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitializationDetector
import org.springframework.boot.test.context.FilteredClassLoader
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.core.env.Environment
import org.springframework.core.io.support.SpringFactoriesLoader
import org.springframework.mock.env.MockEnvironment

class HibernateReactiveDependsOnDatabaseInitializationDetectorTest : DescribeSpec({
    describe("HibernateReactiveDependsOnDatabaseInitializationDetector") {
        it("is registered in spring.factories") {
            val detectors = SpringFactoriesLoader
                .forDefaultResourceLocation(
                    HibernateReactiveDependsOnDatabaseInitializationDetector::class.java.classLoader,
                )
                .load(
                    DependsOnDatabaseInitializationDetector::class.java,
                    SpringFactoriesLoader.ArgumentResolver.of(Environment::class.java, MockEnvironment()),
                )

            detectors.map { it::class.java.name } shouldContain
                HibernateReactiveDependsOnDatabaseInitializationDetector::class.java.name
        }

        it("detects both SessionFactory and Mutiny.SessionFactory beans") {
            val beanFactory = DefaultListableBeanFactory().apply {
                registerBeanDefinition("hibernateSessionFactory", RootBeanDefinition(SessionFactory::class.java))
                registerBeanDefinition("reactiveSessionFactory", RootBeanDefinition(Mutiny.SessionFactory::class.java))
                registerBeanDefinition("unrelatedBean", RootBeanDefinition(String::class.java))
            }

            val detected = HibernateReactiveDependsOnDatabaseInitializationDetector().detect(beanFactory)

            detected shouldContainExactlyInAnyOrder setOf("hibernateSessionFactory", "reactiveSessionFactory")
        }

        it("detects a user-provided Mutiny.SessionFactory bean when no SessionFactory exists") {
            val beanFactory = DefaultListableBeanFactory().apply {
                registerBeanDefinition("customSessionFactory", RootBeanDefinition(Mutiny.SessionFactory::class.java))
            }

            val detected = HibernateReactiveDependsOnDatabaseInitializationDetector().detect(beanFactory)

            detected shouldContainExactlyInAnyOrder setOf("customSessionFactory")
        }

        it("wires hibernateSessionFactory and reactiveSessionFactory to depend on liquibase") {
            val mockMutinySessionFactory = mockk<Mutiny.SessionFactory>(relaxed = true)
            val mockSessionFactory = mockk<SessionFactory>(relaxed = true) {
                every { unwrap(Mutiny.SessionFactory::class.java) } returns mockMutinySessionFactory
            }

            ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(HibernateReactiveAutoConfiguration::class.java))
                .withBean("liquibase", SpringLiquibase::class.java, { mockk<SpringLiquibase>(relaxed = true) })
                .withBean("hibernateSessionFactory", SessionFactory::class.java, { mockSessionFactory })
                .run { context ->
                    context.startupFailure shouldBe null

                    val sessionFactoryDeps = context.beanFactory
                        .getBeanDefinition("hibernateSessionFactory")
                        .dependsOn
                        ?.toList()
                        .shouldNotBeNull()
                    sessionFactoryDeps shouldContain "liquibase"

                    val reactiveFactoryDeps = context.beanFactory
                        .getBeanDefinition("reactiveSessionFactory")
                        .dependsOn
                        ?.toList()
                        .shouldNotBeNull()
                    reactiveFactoryDeps shouldContain "liquibase"
                }
        }

        it("wires a custom Mutiny.SessionFactory bean to depend on liquibase") {
            ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(HibernateReactiveAutoConfiguration::class.java))
                .withBean("liquibase", SpringLiquibase::class.java, { mockk<SpringLiquibase>(relaxed = true) })
                .withBean("userSessionFactory", Mutiny.SessionFactory::class.java, {
                    mockk<Mutiny.SessionFactory>(relaxed = true)
                })
                .run { context ->
                    context.startupFailure shouldBe null

                    val deps = context.beanFactory
                        .getBeanDefinition("userSessionFactory")
                        .dependsOn
                        ?.toList()
                        .shouldNotBeNull()
                    deps shouldContain "liquibase"
                }
        }

        it("starts cleanly when spring-boot-sql dependency package is absent") {
            ApplicationContextRunner()
                .withClassLoader(FilteredClassLoader("org.springframework.boot.sql.init.dependency"))
                .withConfiguration(AutoConfigurations.of(HibernateReactiveAutoConfiguration::class.java))
                .withBean("userSessionFactory", Mutiny.SessionFactory::class.java, {
                    mockk<Mutiny.SessionFactory>(relaxed = true)
                })
                .run { context ->
                    context.startupFailure shouldBe null
                }
        }
    }
})
