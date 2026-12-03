package io.clroot.hibernate.reactive.spring.boot.observability

import io.clroot.hibernate.reactive.ReactivePersistenceObserver
import io.clroot.hibernate.reactive.repository.runtime.RepositoryQueryObserver
import io.clroot.hibernate.reactive.spring.boot.autoconfigure.HibernateReactiveAutoConfiguration
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.observation.ObservationRegistry
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean

/**
 * Auto-configuration that wires Micrometer observations and metrics into Hibernate Reactive
 * transactions, sessions, and repositories when Micrometer is on the classpath and an
 * [ObservationRegistry] bean is available.
 */
@AutoConfiguration(
    afterName = [
        "org.springframework.boot.actuate.autoconfigure.observation.ObservationAutoConfiguration",
        "org.springframework.boot.actuate.autoconfigure.metrics.MetricsAutoConfiguration",
        "org.springframework.boot.micrometer.observation.autoconfigure.ObservationAutoConfiguration",
        "org.springframework.boot.micrometer.metrics.autoconfigure.MetricsAutoConfiguration",
    ],
    before = [HibernateReactiveAutoConfiguration::class],
)
@ConditionalOnClass(ObservationRegistry::class, MeterRegistry::class)
@ConditionalOnBean(ObservationRegistry::class)
@ConditionalOnProperty(
    prefix = "spring.jpa.properties.hibernate.reactive.observability",
    name = ["enabled"],
    havingValue = "true",
    matchIfMissing = true,
)
internal class HibernateReactiveObservabilityAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(
        ReactivePersistenceObserver::class,
        RepositoryQueryObserver::class,
        TransactionManagerObserver::class,
    )
    public fun micrometerHibernateReactiveObserver(
        observationRegistry: ObservationRegistry,
        meterRegistryProvider: ObjectProvider<MeterRegistry>,
    ): MicrometerHibernateReactiveObserver =
        MicrometerHibernateReactiveObserver(
            observationRegistry = observationRegistry,
            meterRegistry = meterRegistryProvider.ifAvailable,
        )
}
