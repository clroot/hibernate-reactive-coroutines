package io.clroot.hibernate.reactive.spring.boot.health

import io.clroot.hibernate.reactive.spring.boot.autoconfigure.HibernateReactiveProperties
import io.smallrye.mutiny.converters.uni.UniReactorConverters
import org.hibernate.engine.jdbc.spi.JdbcServices
import org.hibernate.reactive.common.spi.Implementor
import org.hibernate.reactive.mutiny.Mutiny
import reactor.core.publisher.Mono
import java.time.Duration

/**
 * Database details returned by a successful [HibernateReactiveHealthProbe] check.
 */
internal data class HibernateReactiveHealthDetails(
    val database: String?,
    val validationQuery: String,
)

/**
 * Executes a non-blocking validation query against [Mutiny.SessionFactory] for Actuator health checks.
 */
internal class HibernateReactiveHealthProbe(
    private val sessionFactory: Mutiny.SessionFactory,
    private val validationQuery: String = HibernateReactiveProperties.HealthSettings.DEFAULT_VALIDATION_QUERY,
    private val timeout: Duration = HibernateReactiveProperties.HealthSettings.DEFAULT_TIMEOUT,
) {
    init {
        require(validationQuery.isNotBlank()) { "Health check validation query must not be blank" }
        require(!timeout.isZero && !timeout.isNegative) { "Health check timeout must be positive" }
    }

    fun check(): Mono<HibernateReactiveHealthDetails> =
        Mono.defer {
            sessionFactory
                .withSession { session ->
                    session.createNativeQuery(validationQuery, Any::class.java).singleResultOrNull
                }
                .convert()
                .with(UniReactorConverters.toMono())
                .timeout(timeout)
                .thenReturn(
                    HibernateReactiveHealthDetails(
                        database = resolveDatabaseName(),
                        validationQuery = validationQuery,
                    ),
                )
        }

    private fun resolveDatabaseName(): String? =
        runCatching {
            (sessionFactory as? Implementor)
                ?.serviceRegistry
                ?.getService(JdbcServices::class.java)
                ?.dialect
                ?.javaClass
                ?.simpleName
                ?.removeSuffix("Dialect")
                ?.takeIf(String::isNotBlank)
        }.getOrNull()
}
