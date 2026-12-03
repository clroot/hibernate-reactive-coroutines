package io.clroot.hibernate.reactive.spring.boot.autoconfigure

import io.vertx.core.impl.VertxThread
import io.vertx.core.spi.VertxThreadFactory
import reactor.core.scheduler.NonBlocking
import java.util.concurrent.TimeUnit

/**
 * Vert.x [VertxThreadFactory] SPI implementation that marks Vert.x event-loop threads
 * with Reactor's [NonBlocking] marker interface.
 *
 * Reactor blocking operators (`Mono.block()`, `Flux.blockFirst()`, etc.) only reject
 * calls when `Thread.currentThread() is NonBlocking`. Because [VertxThread] does not
 * implement [NonBlocking], Reactor blocking calls inside `transactional {}` or
 * `@Transactional` — and in WebFlux handlers when `share-event-loops: true` — would
 * otherwise block the event loop without throwing.
 *
 * Worker threads (`worker = true`) retain the standard [VertxThread] type so blocking
 * work on Vert.x worker pools remains allowed. Registered via `META-INF/services`
 * using Vert.x's official `VertxServiceProvider` SPI, so any explicitly configured
 * `VertxThreadFactory` takes precedence.
 */
public class ReactorNonBlockingVertxThreadFactory : VertxThreadFactory {
    override fun newVertxThread(
        target: Runnable,
        name: String,
        worker: Boolean,
        maxExecTime: Long,
        maxExecTimeUnit: TimeUnit,
    ): VertxThread =
        if (worker) {
            VertxThread(target, name, true, maxExecTime, maxExecTimeUnit)
        } else {
            NonBlockingVertxThread(target, name, maxExecTime, maxExecTimeUnit)
        }

    private class NonBlockingVertxThread(
        target: Runnable,
        name: String,
        maxExecTime: Long,
        maxExecTimeUnit: TimeUnit,
    ) : VertxThread(target, name, false, maxExecTime, maxExecTimeUnit), NonBlocking
}
