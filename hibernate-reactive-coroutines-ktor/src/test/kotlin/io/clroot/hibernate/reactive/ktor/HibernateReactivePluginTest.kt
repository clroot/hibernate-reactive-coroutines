package io.clroot.hibernate.reactive.ktor

import io.clroot.hibernate.reactive.ReactiveSessionProvider
import io.clroot.hibernate.reactive.ReactiveTransactionExecutor
import io.clroot.hibernate.reactive.repository.CoroutineCrudRepository
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.server.application.install
import io.ktor.server.plugins.di.dependencies
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import io.ktor.util.reflect.typeInfo
import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.runs
import io.mockk.verify
import io.mockk.verifyOrder
import io.smallrye.mutiny.Uni
import io.vertx.core.Future
import io.vertx.core.Vertx
import org.hibernate.reactive.common.spi.Implementor
import org.hibernate.reactive.mutiny.Mutiny
import org.hibernate.reactive.vertx.VertxInstance
import org.hibernate.reactive.vertx.impl.ProvidedVertxInstance
import org.hibernate.service.ServiceRegistry
import java.lang.reflect.Proxy
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

class HibernateReactivePluginTest : DescribeSpec({
    describe("resource ownership") {
        it("does not open a request-wide session and preserves external resources by default") {
            val sessionFactory = mockk<Mutiny.SessionFactory>(relaxed = true)
            val vertx = Vertx.vertx()
            every { sessionFactory.close() } just runs

            try {
                testApplication {
                    application {
                        install(HibernateReactive) {
                            this.sessionFactory = sessionFactory
                            this.vertx = vertx
                        }
                        routing {
                            get("/ping") { call.respondText("pong") }
                        }
                    }

                    client.get("/ping").bodyAsText() shouldBe "pong"
                }

                confirmVerified(sessionFactory)
            } finally {
                vertx.close().toCompletionStage().toCompletableFuture().join()
            }
        }

        it("closes external resources only when explicitly configured") {
            val sessionFactory = mockk<Mutiny.SessionFactory>(relaxed = true)
            val vertx = mockk<Vertx>()
            every { sessionFactory.close() } just runs
            every { vertx.close() } returns Future.succeededFuture()

            testApplication {
                application {
                    install(HibernateReactive) {
                        this.sessionFactory = sessionFactory
                        this.vertx = vertx
                        closeExternalSessionFactory = true
                        closeExternalVertx = true
                    }
                }
                startApplication()
            }

            verify(exactly = 1) { sessionFactory.close() }
            verify(exactly = 1) { vertx.close() }
            verifyOrder {
                sessionFactory.close()
                vertx.close()
            }
        }
    }

    describe("registration and access") {
        it("rejects a Vert.x instance that does not match an external session factory") {
            val factoryVertx = Vertx.vertx()
            val configuredVertx = Vertx.vertx()
            val serviceRegistry = mockk<ServiceRegistry>()
            every { serviceRegistry.getService(VertxInstance::class.java) } returns
                ProvidedVertxInstance(factoryVertx)
            val sessionFactory = Proxy.newProxyInstance(
                javaClass.classLoader,
                arrayOf(Mutiny.SessionFactory::class.java, Implementor::class.java),
            ) { _, method, _ ->
                when (method.name) {
                    "getServiceRegistry" -> serviceRegistry
                    "getUuid" -> "external-test"
                    "isOpen" -> true
                    "close" -> Unit
                    else -> null
                }
            } as Mutiny.SessionFactory

            try {
                val exception = shouldThrow<IllegalArgumentException> {
                    testApplication {
                        application {
                            install(HibernateReactive) {
                                this.sessionFactory = sessionFactory
                                vertx = configuredVertx
                            }
                        }
                    }
                }
                exception.message shouldContain "must be the instance used"
            } finally {
                factoryVertx.close().toCompletionStage().toCompletableFuture().join()
                configuredVertx.close().toCompletionStage().toCompletableFuture().join()
            }
        }

        it("rejects a repository with a non-suspend query method at startup") {
            val message = startupFailure<NonSuspendRepository>()

            message shouldContain "NonSuspendRepository.findByName' must be a suspend function"
        }

        it("rejects a repository with overloads that share a name and argument count at startup") {
            val message = startupFailure<AmbiguousOverloadRepository>()

            message shouldContain "ambiguous overloads for 'findByName#1'"
        }

        it("registers a repository entity as a managed entity") {
            val configuration = HibernateReactiveConfiguration()

            configuration.repository<UnregisteredRepository, UnregisteredEntity, Long>()

            configuration.entityClasses shouldBe setOf(UnregisteredEntity::class.java)
        }

        it("publishes generic repositories to Ktor dependency injection") {
            val sessionFactory = mockk<Mutiny.SessionFactory>(relaxed = true)
            val repository = mockk<GenericRepository<UnregisteredEntity>>()
            val configuration = HibernateReactiveConfiguration().apply {
                repository<GenericRepository<UnregisteredEntity>, UnregisteredEntity, Long>()
            }
            val repositoryType = configuration.repositoryRegistrations
                .getValue(GenericRepository::class.java)
                .repositoryType
            repositoryType shouldBe typeInfo<GenericRepository<UnregisteredEntity>>()

            val vertx = Vertx.vertx()
            val resources = HibernateReactiveResources(
                sessionFactory = sessionFactory,
                sessionProvider = ReactiveSessionProvider(sessionFactory),
                transactionExecutor = ReactiveTransactionExecutor(sessionFactory),
                vertx = vertx,
                repositories = mapOf(
                    GenericRepository::class.java to RegisteredRepository(repositoryType, repository),
                ),
                closeSessionFactory = false,
                closeVertx = false,
            )

            try {
                testApplication {
                    application {
                        KtorDependencyInjectionBridge.install(this, resources)

                        val injectedRepository: GenericRepository<UnregisteredEntity> by dependencies
                        injectedRepository shouldBe repository
                    }
                    startApplication()
                }
            } finally {
                vertx.close().toCompletionStage().toCompletableFuture().join()
            }
        }

        it("optionally publishes infrastructure to Ktor dependency injection") {
            val sessionFactory = mockk<Mutiny.SessionFactory>(relaxed = true)
            val vertx = Vertx.vertx()
            every { sessionFactory.close() } just runs

            try {
                testApplication {
                    application {
                        install(HibernateReactive) {
                            this.sessionFactory = sessionFactory
                            this.vertx = vertx
                            dependencyInjection = true
                        }

                        val injectedResources: HibernateReactiveResources by dependencies
                        val injectedExecutor: ReactiveTransactionExecutor by dependencies
                        injectedResources.sessionFactory shouldBe hibernateSessionFactory
                        injectedExecutor shouldBe hibernateTransactionExecutor
                    }
                    startApplication()
                }

                verify(exactly = 0) { sessionFactory.close() }
            } finally {
                vertx.close().toCompletionStage().toCompletableFuture().join()
            }
        }

        it("rejects blocking Mutiny calls on Vert.x event loops once installed") {
            val sessionFactory = mockk<Mutiny.SessionFactory>(relaxed = true)
            val vertx = Vertx.vertx()
            every { sessionFactory.close() } just runs

            try {
                testApplication {
                    application {
                        install(HibernateReactive) {
                            this.sessionFactory = sessionFactory
                            this.vertx = vertx
                        }
                    }
                    startApplication()
                }

                val thrown = CompletableFuture<Throwable?>()
                vertx.runOnContext {
                    thrown.complete(
                        runCatching {
                            Uni.createFrom().item(1).await().indefinitely()
                        }.exceptionOrNull(),
                    )
                }
                (thrown.get(5, TimeUnit.SECONDS) is IllegalStateException) shouldBe true
            } finally {
                vertx.close().toCompletionStage().toCompletableFuture().join()
            }
        }
    }
})

private inline fun <reified R : CoroutineCrudRepository<UnregisteredEntity, Long>> startupFailure(): String? {
    val sessionFactory = mockk<Mutiny.SessionFactory>(relaxed = true)
    val vertx = Vertx.vertx()
    try {
        return shouldThrow<IllegalStateException> {
            testApplication {
                application {
                    install(HibernateReactive) {
                        this.sessionFactory = sessionFactory
                        this.vertx = vertx
                        repository<R, UnregisteredEntity, Long>()
                    }
                }
                startApplication()
            }
        }.message
    } finally {
        vertx.close().toCompletionStage().toCompletableFuture().join()
    }
}

private class UnregisteredEntity(val id: Long)

private interface UnregisteredRepository : CoroutineCrudRepository<UnregisteredEntity, Long>

private interface GenericRepository<T : Any> : CoroutineCrudRepository<T, Long>

private interface NonSuspendRepository : CoroutineCrudRepository<UnregisteredEntity, Long> {
    fun findByName(name: String): List<UnregisteredEntity>
}

private interface AmbiguousOverloadRepository : CoroutineCrudRepository<UnregisteredEntity, Long> {
    suspend fun findByName(name: String): List<UnregisteredEntity>

    suspend fun findByName(id: Long): List<UnregisteredEntity>
}
