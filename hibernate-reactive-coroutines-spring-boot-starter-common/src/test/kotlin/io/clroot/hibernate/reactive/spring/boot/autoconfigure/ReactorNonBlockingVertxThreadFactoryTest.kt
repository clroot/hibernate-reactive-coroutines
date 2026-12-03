package io.clroot.hibernate.reactive.spring.boot.autoconfigure

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.vertx.core.Vertx
import io.vertx.core.impl.VertxThread
import io.vertx.core.internal.VertxBootstrap
import io.vertx.core.spi.VertxThreadFactory
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import reactor.core.scheduler.NonBlocking
import reactor.core.scheduler.Schedulers
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

class ReactorNonBlockingVertxThreadFactoryTest : DescribeSpec({
    describe("ReactorNonBlockingVertxThreadFactory") {
        val factory = ReactorNonBlockingVertxThreadFactory()

        it("marks event-loop threads as NonBlocking and leaves worker threads unrestricted") {
            val eventLoopThread = factory.newVertxThread({}, "el-thread", false, 1, TimeUnit.SECONDS)
            val workerThread = factory.newVertxThread({}, "worker-thread", true, 1, TimeUnit.SECONDS)

            (eventLoopThread is NonBlocking) shouldBe true
            eventLoopThread.isWorker shouldBe false
            eventLoopThread.permitBlockingCalls() shouldBe false

            (workerThread is NonBlocking) shouldBe false
            workerThread.isWorker shouldBe true
            workerThread.permitBlockingCalls() shouldBe true
        }

        it("discovers the factory via VertxServiceProvider SPI and blocks Reactor blocking calls on event loops") {
            val vertx = Vertx.vertx()
            try {
                runOnEventLoop(vertx) {
                    val thread = Thread.currentThread()
                    (thread is VertxThread) shouldBe true
                    (thread is NonBlocking) shouldBe true
                    Schedulers.isInNonBlockingThread() shouldBe true

                    val monoError = shouldThrow<IllegalStateException> {
                        Mono.defer { Mono.just(1) }.block()
                    }
                    monoError.message shouldContain "blocking, which is not supported"

                    shouldThrow<IllegalStateException> {
                        Flux.just(1, 2).blockFirst()
                    }

                    shouldThrow<IllegalStateException> {
                        Flux.just(1, 2).toIterable().toList()
                    }
                }

                val workerResult = vertx.executeBlocking(
                    Callable {
                        (Thread.currentThread() is NonBlocking) shouldBe false
                        Mono.defer { Mono.just(7) }.block()
                    },
                ).toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS)
                workerResult shouldBe 7
            } finally {
                vertx.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS)
            }
        }

        it("backs off when an explicit VertxThreadFactory is configured") {
            val customFactory = object : VertxThreadFactory {
                override fun newVertxThread(
                    target: Runnable,
                    name: String,
                    worker: Boolean,
                    maxExecTime: Long,
                    maxExecTimeUnit: TimeUnit,
                ): VertxThread = VertxThread(target, "custom-$name", worker, maxExecTime, maxExecTimeUnit)
            }

            val vertx = VertxBootstrap.create()
                .threadFactory(customFactory)
                .init()
                .vertx()
            try {
                runOnEventLoop(vertx) {
                    val thread = Thread.currentThread()
                    thread.name.startsWith("custom-") shouldBe true
                    (thread is NonBlocking) shouldBe false
                }
            } finally {
                vertx.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS)
            }
        }
    }
})

private fun runOnEventLoop(vertx: Vertx, block: () -> Unit) {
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
