package io.clroot.hibernate.reactive.spring.boot.health

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.every
import io.mockk.mockk
import io.smallrye.mutiny.Uni
import org.hibernate.dialect.PostgreSQLDialect
import org.hibernate.engine.jdbc.spi.JdbcServices
import org.hibernate.reactive.common.spi.Implementor
import org.hibernate.reactive.mutiny.Mutiny
import org.hibernate.service.ServiceRegistry
import java.time.Duration
import java.util.concurrent.TimeoutException
import java.util.function.Function

class HibernateReactiveHealthProbeTest : DescribeSpec({
    describe("HibernateReactiveHealthProbe") {
        it("rejects blank validationQuery and non-positive timeout") {
            val sessionFactory = mockk<Mutiny.SessionFactory>()

            shouldThrow<IllegalArgumentException> {
                HibernateReactiveHealthProbe(sessionFactory, validationQuery = "  ")
            }
            shouldThrow<IllegalArgumentException> {
                HibernateReactiveHealthProbe(sessionFactory, timeout = Duration.ZERO)
            }
            shouldThrow<IllegalArgumentException> {
                HibernateReactiveHealthProbe(sessionFactory, timeout = Duration.ofMillis(-1))
            }
        }

        it("returns database dialect name and validationQuery when probe succeeds") {
            val session = mockk<Mutiny.Session>()
            val query = mockk<Mutiny.SelectionQuery<Any>>()
            val jdbcServices = mockk<JdbcServices> {
                every { dialect } returns mockk<PostgreSQLDialect>()
            }
            val registry = mockk<ServiceRegistry> {
                every { getService(JdbcServices::class.java) } returns jdbcServices
            }
            val sessionFactory = mockk<Mutiny.SessionFactory>(moreInterfaces = arrayOf(Implementor::class))

            every { (sessionFactory as Implementor).serviceRegistry } returns registry
            every { session.createNativeQuery("SELECT 1", Any::class.java) } returns query
            every { query.singleResultOrNull } returns Uni.createFrom().item(1)
            every { sessionFactory.withSession(any<Function<Mutiny.Session, Uni<Any>>>()) } answers {
                firstArg<Function<Mutiny.Session, Uni<Any>>>().apply(session)
            }

            val details = HibernateReactiveHealthProbe(sessionFactory).check().block()!!
            details.database shouldBe "PostgreSQL"
            details.validationQuery shouldBe "SELECT 1"
        }

        it("returns null database when sessionFactory does not expose Implementor") {
            val session = mockk<Mutiny.Session>()
            val query = mockk<Mutiny.SelectionQuery<Any>>()
            val sessionFactory = mockk<Mutiny.SessionFactory>()

            every { session.createNativeQuery("SELECT 1", Any::class.java) } returns query
            every { query.singleResultOrNull } returns Uni.createFrom().nullItem()
            every { sessionFactory.withSession(any<Function<Mutiny.Session, Uni<Any>>>()) } answers {
                firstArg<Function<Mutiny.Session, Uni<Any>>>().apply(session)
            }

            val details = HibernateReactiveHealthProbe(sessionFactory).check().block()!!
            details.database.shouldBeNull()
            details.validationQuery shouldBe "SELECT 1"
        }

        it("propagates query failures") {
            val session = mockk<Mutiny.Session>()
            val query = mockk<Mutiny.SelectionQuery<Any>>()
            val sessionFactory = mockk<Mutiny.SessionFactory>()

            every { session.createNativeQuery("SELECT 1", Any::class.java) } returns query
            every { query.singleResultOrNull } returns Uni.createFrom().failure(IllegalStateException("db down"))
            every { sessionFactory.withSession(any<Function<Mutiny.Session, Uni<Any>>>()) } answers {
                firstArg<Function<Mutiny.Session, Uni<Any>>>().apply(session)
            }

            shouldThrow<IllegalStateException> {
                HibernateReactiveHealthProbe(sessionFactory).check().block()
            }.message shouldBe "db down"
        }

        it("fails with TimeoutException when validation query exceeds timeout") {
            val session = mockk<Mutiny.Session>()
            val query = mockk<Mutiny.SelectionQuery<Any>>()
            val sessionFactory = mockk<Mutiny.SessionFactory>()

            every { session.createNativeQuery("SELECT 1", Any::class.java) } returns query
            every { query.singleResultOrNull } returns Uni.createFrom().nothing()
            every { sessionFactory.withSession(any<Function<Mutiny.Session, Uni<Any>>>()) } answers {
                firstArg<Function<Mutiny.Session, Uni<Any>>>().apply(session)
            }

            val thrown = shouldThrow<Exception> {
                HibernateReactiveHealthProbe(sessionFactory, timeout = Duration.ofMillis(50)).check().block()
            }
            thrown.cause.shouldBeInstanceOf<TimeoutException>()
        }
    }
})
