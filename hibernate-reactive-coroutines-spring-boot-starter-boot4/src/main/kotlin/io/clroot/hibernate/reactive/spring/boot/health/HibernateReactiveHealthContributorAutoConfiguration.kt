package io.clroot.hibernate.reactive.spring.boot.health

import io.clroot.hibernate.reactive.spring.boot.autoconfigure.HibernateReactiveAutoConfiguration
import io.clroot.hibernate.reactive.spring.boot.autoconfigure.HibernateReactiveProperties
import org.hibernate.reactive.mutiny.Mutiny
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.health.autoconfigure.contributor.ConditionalOnEnabledHealthIndicator
import org.springframework.boot.health.contributor.AbstractReactiveHealthIndicator
import org.springframework.boot.health.contributor.Health
import org.springframework.boot.health.contributor.ReactiveHealthIndicator
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import reactor.core.publisher.Mono

/**
 * Auto-configuration that registers a Spring Boot Actuator [ReactiveHealthIndicator] for
 * Hibernate Reactive's [Mutiny.SessionFactory] on Spring Boot 4.
 */
@AutoConfiguration(after = [HibernateReactiveAutoConfiguration::class])
@ConditionalOnClass(
    ReactiveHealthIndicator::class,
    ConditionalOnEnabledHealthIndicator::class,
    Mutiny.SessionFactory::class,
)
@ConditionalOnBean(Mutiny.SessionFactory::class)
internal class HibernateReactiveHealthContributorAutoConfiguration {

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnEnabledHealthIndicator("hibernateReactive")
    @EnableConfigurationProperties(HibernateReactiveProperties::class)
    class HealthIndicatorConfiguration {
        @Bean
        @ConditionalOnMissingBean(name = ["hibernateReactiveHealthIndicator"])
        fun hibernateReactiveHealthIndicator(
            sessionFactory: Mutiny.SessionFactory,
            properties: HibernateReactiveProperties,
        ): ReactiveHealthIndicator =
            HibernateReactiveHealthIndicator(
                HibernateReactiveHealthProbe(
                    sessionFactory = sessionFactory,
                    validationQuery = properties.health.validationQuery,
                    timeout = properties.health.timeout,
                ),
            )
    }

    private class HibernateReactiveHealthIndicator(
        private val probe: HibernateReactiveHealthProbe,
    ) : AbstractReactiveHealthIndicator("Hibernate Reactive health check failed") {

        override fun doHealthCheck(builder: Health.Builder): Mono<Health> =
            probe.check().map { details ->
                builder.up().apply {
                    details.database?.let { withDetail("database", it) }
                    withDetail("validationQuery", details.validationQuery)
                }.build()
            }
    }
}
