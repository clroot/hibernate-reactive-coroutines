package io.clroot.hibernate.reactive.test

import io.clroot.hibernate.reactive.spring.boot.health.HibernateReactiveHealthProbe
import io.kotest.matchers.shouldBe
import org.hibernate.reactive.mutiny.Mutiny
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.ApplicationContext

@SpringBootTest(classes = [TestApplication::class])
class HibernateReactiveHealthProbeIntegrationTest : IntegrationTestBase() {

    @Autowired
    private lateinit var applicationContext: ApplicationContext

    @Autowired
    private lateinit var sessionFactory: Mutiny.SessionFactory

    init {
        describe("Hibernate Reactive Actuator health probe") {
            it("registers the health indicator bean and validates PostgreSQL connectivity") {
                applicationContext.containsBean("hibernateReactiveHealthIndicator") shouldBe true

                val details = HibernateReactiveHealthProbe(sessionFactory).check().block()!!
                details.database shouldBe "PostgreSQL"
                details.validationQuery shouldBe "SELECT 1"
            }
        }
    }
}
