package io.clroot.hibernate.reactive

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.smallrye.mutiny.Multi
import io.smallrye.mutiny.Uni
import io.smallrye.mutiny.infrastructure.Infrastructure
import io.vertx.core.Vertx
import io.vertx.core.impl.VertxThread
import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.function.BooleanSupplier

class MutinyBlockingGuardTest : DescribeSpec({
    afterSpec {
        MutinyBlockingGuard.resetForTesting()
        MutinyBlockingGuard.install()
    }

    describe("isVertxEventLoopThread") {
        it("returns true only for non-worker VertxThreads that disallow blocking") {
            val eventLoopThread = VertxThread({}, "event-loop", false, 1, TimeUnit.SECONDS)
            val workerThread = VertxThread({}, "worker", true, 1, TimeUnit.SECONDS)
            val blockingAllowedEventLoopThread = object : VertxThread({}, "blocking-el", false, 1, TimeUnit.SECONDS) {
                override fun permitBlockingCalls(): Boolean = true
            }
            val regularThread = Thread({}, "regular")

            MutinyBlockingGuard.isVertxEventLoopThread(eventLoopThread) shouldBe true
            MutinyBlockingGuard.isVertxEventLoopThread(workerThread) shouldBe false
            MutinyBlockingGuard.isVertxEventLoopThread(blockingAllowedEventLoopThread) shouldBe false
            MutinyBlockingGuard.isVertxEventLoopThread(regularThread) shouldBe false
        }
    }

    describe("MutinyBlockingGuard.install") {
        it("rejects Mutiny blocking calls on a Vert.x event loop and allows them elsewhere") {
            MutinyBlockingGuard.resetForTesting()
            MutinyBlockingGuard.install()

            val vertx = Vertx.vertx()
            try {
                runOnVertxEventLoop(vertx) {
                    val indefiniteError = shouldThrow<IllegalStateException> {
                        Uni.createFrom().item(1).await().indefinitely()
                    }
                    indefiniteError.message shouldContain "cannot be blocked"

                    shouldThrow<IllegalStateException> {
                        Uni.createFrom().item(1).await().atMost(Duration.ofSeconds(1))
                    }

                    shouldThrow<IllegalStateException> {
                        Uni.createFrom().emitter<Int> { emitter -> emitter.complete(1) }
                            .await()
                            .indefinitely()
                    }

                    shouldThrow<IllegalStateException> {
                        Multi.createFrom().emitter<Int> { /* pending async emission */ }
                            .subscribe()
                            .asIterable()
                            .toList()
                    }
                }

                // Regular thread remains allowed.
                Uni.createFrom().item(1).await().indefinitely() shouldBe 1

                // Vert.x worker thread remains allowed.
                val workerResult = vertx.executeBlocking(
                    Callable { Uni.createFrom().item(42).await().indefinitely() },
                ).toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS)
                workerResult shouldBe 42
            } finally {
                vertx.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS)
                MutinyBlockingGuard.resetForTesting()
                MutinyBlockingGuard.install()
            }
        }

        it("is idempotent per level and upgrades from VERTX_ONLY to EXTENDED") {
            try {
                MutinyBlockingGuard.resetForTesting()
                MutinyBlockingGuard.install()

                val customSupplier = BooleanSupplier { false }
                Infrastructure.setCanCallerThreadBeBlockedSupplier(customSupplier)

                // A second install() must not clobber the application's supplier.
                MutinyBlockingGuard.install()
                Infrastructure.canCallerThreadBeBlocked() shouldBe false

                // Reset back to VERTX_ONLY, then verify upgrade to EXTENDED.
                MutinyBlockingGuard.resetForTesting()
                MutinyBlockingGuard.install()
                Infrastructure.canCallerThreadBeBlocked() shouldBe true

                var allowBlocking = true
                MutinyBlockingGuard.installWithAdditionalCheck { allowBlocking }
                Infrastructure.canCallerThreadBeBlocked() shouldBe true
                allowBlocking = false
                Infrastructure.canCallerThreadBeBlocked() shouldBe false

                // Once EXTENDED, neither install() nor installWithAdditionalCheck() overwrites a custom supplier.
                Infrastructure.setCanCallerThreadBeBlockedSupplier { true }
                MutinyBlockingGuard.install()
                MutinyBlockingGuard.installWithAdditionalCheck { false }
                Infrastructure.canCallerThreadBeBlocked() shouldBe true
            } finally {
                MutinyBlockingGuard.resetForTesting()
                MutinyBlockingGuard.install()
            }
        }
    }
})

private fun runOnVertxEventLoop(vertx: Vertx, block: () -> Unit) {
    val result = CompletableFuture<Unit>()
    vertx.runOnContext {
        try {
            block()
            result.complete(Unit)
        } catch (t: Throwable) {
            result.completeExceptionally(t)
        }
    }
    result.get(5, TimeUnit.SECONDS)
}
