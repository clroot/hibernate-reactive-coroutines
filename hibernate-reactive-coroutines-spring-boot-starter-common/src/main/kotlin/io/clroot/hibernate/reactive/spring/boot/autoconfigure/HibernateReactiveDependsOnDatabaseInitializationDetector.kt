package io.clroot.hibernate.reactive.spring.boot.autoconfigure

import org.hibernate.SessionFactory
import org.hibernate.reactive.mutiny.Mutiny
import org.springframework.boot.sql.init.dependency.AbstractBeansOfTypeDependsOnDatabaseInitializationDetector
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitializationDetector

/**
 * [DependsOnDatabaseInitializationDetector] for Hibernate Reactive session factory beans.
 *
 * Ensures database initializers such as Liquibase, Flyway, and Spring SQL init scripts complete
 * before Hibernate Reactive initializes and validates the schema.
 */
internal class HibernateReactiveDependsOnDatabaseInitializationDetector :
    AbstractBeansOfTypeDependsOnDatabaseInitializationDetector() {
    override fun getDependsOnDatabaseInitializationBeanTypes(): Set<Class<*>> =
        setOf(SessionFactory::class.java, Mutiny.SessionFactory::class.java)
}
