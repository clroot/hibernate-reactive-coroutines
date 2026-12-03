package io.clroot.hibernate.reactive.test

import io.clroot.hibernate.reactive.ReactiveTransactionExecutor
import io.clroot.hibernate.reactive.ReadOnlyTransactionException
import io.clroot.hibernate.reactive.test.entity.TestEntity
import io.clroot.hibernate.reactive.test.repository.TestEntityRepository
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.data.domain.PageRequest

@SpringBootTest(classes = [TestApplication::class])
class PessimisticLockIntegrationTest : IntegrationTestBase() {

    @Autowired
    private lateinit var testEntityRepository: TestEntityRepository

    @Autowired
    private lateinit var tx: ReactiveTransactionExecutor

    init {
        describe("@Lock repository queries against PostgreSQL") {
            it("serializes concurrent read-modify-write via derived PESSIMISTIC_WRITE") {
                tx.transactional {
                    testEntityRepository.save(TestEntity(name = "pessimistic-derived", value = 0))
                }

                val workers = 5
                coroutineScope {
                    (1..workers).map {
                        async {
                            tx.transactional {
                                val entity = checkNotNull(
                                    testEntityRepository.findLockedByName("pessimistic-derived"),
                                )
                                val current = entity.value
                                delay(25)
                                entity.value = current + 1
                                testEntityRepository.save(entity)
                            }
                        }
                    }.awaitAll()
                }

                val finalEntity = tx.readOnly {
                    testEntityRepository.findByName("pessimistic-derived")
                }
                finalEntity?.value shouldBe workers
            }

            it("serializes concurrent read-modify-write via @Query PESSIMISTIC_WRITE") {
                tx.transactional {
                    testEntityRepository.save(TestEntity(name = "pessimistic-query", value = 0))
                }

                val workers = 5
                coroutineScope {
                    (1..workers).map {
                        async {
                            tx.transactional {
                                val entity = checkNotNull(
                                    testEntityRepository.findByNameForUpdate("pessimistic-query"),
                                )
                                val current = entity.value
                                delay(25)
                                entity.value = current + 1
                                testEntityRepository.save(entity)
                            }
                        }
                    }.awaitAll()
                }

                val finalEntity = tx.readOnly {
                    testEntityRepository.findByName("pessimistic-query")
                }
                finalEntity?.value shouldBe workers
            }

            it("rejects write lock queries inside a read-only transaction") {
                tx.transactional {
                    testEntityRepository.save(TestEntity(name = "readonly-lock-target", value = 1))
                }

                shouldThrow<ReadOnlyTransactionException> {
                    tx.readOnly {
                        testEntityRepository.findLockedByName("readonly-lock-target")
                    }
                }
            }

            it("executes PESSIMISTIC_READ queries inside a read-only transaction") {
                tx.transactional {
                    testEntityRepository.save(TestEntity(name = "read-lock-target", value = 7))
                }

                val found = tx.readOnly {
                    testEntityRepository.findReadLockedByName("read-lock-target")
                }
                found?.value shouldBe 7
            }

            it("executes paged PESSIMISTIC_WRITE queries without locking COUNT(*)") {
                tx.transactional {
                    testEntityRepository.save(TestEntity(name = "paged-lock-1", value = 42))
                    testEntityRepository.save(TestEntity(name = "paged-lock-2", value = 42))
                    testEntityRepository.save(TestEntity(name = "paged-lock-3", value = 42))
                }

                val page = tx.transactional {
                    testEntityRepository.findLockedAllByValue(42, PageRequest.of(0, 2))
                }

                page.content shouldHaveSize 2
                page.totalElements shouldBe 3L
            }
        }
    }
}
