package io.clroot.hibernate.reactive.spring.boot.migration

import io.clroot.hibernate.reactive.ReactiveTransactionExecutor
import io.clroot.hibernate.reactive.test.container.PostgreSQLTestContainer
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.smallrye.mutiny.coroutines.awaitSuspending
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.hibernate.reactive.mutiny.Mutiny
import org.springframework.boot.WebApplicationType
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.builder.SpringApplicationBuilder
import java.util.UUID

@Entity
@Table(name = "migration_order_items")
class MigrationOrderItem(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
    @Column(nullable = false)
    val label: String,
)

@SpringBootApplication
class MigrationOrderTestApplication

class SchemaMigrationOrderingIntegrationTest : DescribeSpec({
    describe("schema migration ordering with ddl-auto=validate") {
        it("runs Liquibase before Hibernate Reactive creates and validates the session factory") {
            val baseJdbcUrl = PostgreSQLTestContainer.start()
            val schemaName = "migration_order_${UUID.randomUUID().toString().replace("-", "").take(12)}"
            PostgreSQLTestContainer.createSchema(schemaName)

            val jdbcUrl = if (baseJdbcUrl.contains("?")) {
                "$baseJdbcUrl&currentSchema=$schemaName"
            } else {
                "$baseJdbcUrl?currentSchema=$schemaName"
            }

            // Pass settings as command-line arguments so they override JVM system properties set by other specs.
            val context = SpringApplicationBuilder(MigrationOrderTestApplication::class.java)
                .web(WebApplicationType.NONE)
                .run(
                    "--spring.datasource.url=$jdbcUrl",
                    "--spring.datasource.username=${PostgreSQLTestContainer.instance.username}",
                    "--spring.datasource.password=${PostgreSQLTestContainer.instance.password}",
                    "--spring.jpa.database-platform=org.hibernate.dialect.PostgreSQLDialect",
                    "--spring.jpa.hibernate.ddl-auto=validate",
                    "--spring.liquibase.enabled=true",
                    "--spring.liquibase.change-log=classpath:db/changelog/migration-order-test.sql",
                    "--spring.liquibase.default-schema=$schemaName",
                )

            try {
                context.environment.getProperty("spring.jpa.hibernate.ddl-auto") shouldBe "validate"
                val dependsOn = context.beanFactory
                    .getBeanDefinition("hibernateSessionFactory")
                    .dependsOn
                    ?.toList()
                    .shouldNotBeNull()
                dependsOn shouldContain "liquibase"

                val tx = context.getBean(ReactiveTransactionExecutor::class.java)
                val sessionFactory = context.getBean(Mutiny.SessionFactory::class.java)

                val savedId = tx.transactional {
                    sessionFactory.withTransaction { session ->
                        val entity = MigrationOrderItem(label = "migrated")
                        session.persist(entity).map { entity.id }
                    }.awaitSuspending()
                }
                savedId.shouldNotBeNull()

                val loaded = tx.readOnly {
                    sessionFactory.withSession { session ->
                        session.find(MigrationOrderItem::class.java, savedId)
                    }.awaitSuspending()
                }
                loaded.shouldNotBeNull()
                loaded.label shouldBe "migrated"
            } finally {
                context.close()
                PostgreSQLTestContainer.dropSchema(schemaName)
            }
        }
    }
})
