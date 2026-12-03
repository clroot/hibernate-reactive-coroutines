package io.clroot.hibernate.reactive

import io.smallrye.mutiny.infrastructure.Infrastructure
import io.vertx.core.impl.VertxThread

/**
 * Installs a SmallRye Mutiny caller-thread blocking guard that rejects blocking Mutiny
 * operators (such as `Uni.await().indefinitely()` and `Multi.subscribe().asIterable()`)
 * on Vert.x event-loop threads.
 *
 * Installation is idempotent per guard level so an application-provided supplier installed
 * afterwards via [Infrastructure.setCanCallerThreadBeBlockedSupplier] is preserved. It is
 * registered programmatically instead of through Mutiny's `ServiceLoader` hooks because
 * `Infrastructure`'s static initializer calls `resetCanCallerThreadBeBlockedSupplier()`
 * after loading service providers.
 */
@InternalHrcApi
public object MutinyBlockingGuard {
    private enum class InstallLevel {
        NONE,
        VERTX_ONLY,
        EXTENDED,
    }

    private var level: InstallLevel = InstallLevel.NONE

    /**
     * Installs the Vert.x event-loop blocking guard if no guard has been installed yet.
     */
    @Synchronized
    public fun install() {
        if (level == InstallLevel.NONE) {
            Infrastructure.setCanCallerThreadBeBlockedSupplier {
                !isVertxEventLoopThread(Thread.currentThread())
            }
            level = InstallLevel.VERTX_ONLY
        }
    }

    /**
     * Installs or upgrades the guard with an additional [canBlock] predicate.
     *
     * Used by integrations (such as Spring Boot / Reactor) to also forbid Mutiny blocking
     * calls on framework non-blocking threads.
     */
    @Synchronized
    public fun installWithAdditionalCheck(canBlock: () -> Boolean) {
        if (level != InstallLevel.EXTENDED) {
            Infrastructure.setCanCallerThreadBeBlockedSupplier {
                !isVertxEventLoopThread(Thread.currentThread()) && canBlock()
            }
            level = InstallLevel.EXTENDED
        }
    }

    /**
     * Returns `true` when [thread] is a non-worker Vert.x event-loop thread that disallows
     * blocking calls.
     */
    public fun isVertxEventLoopThread(thread: Thread = Thread.currentThread()): Boolean =
        thread is VertxThread && !thread.isWorker && !thread.permitBlockingCalls()

    @Synchronized
    internal fun resetForTesting() {
        level = InstallLevel.NONE
        Infrastructure.resetCanCallerThreadBeBlockedSupplier()
    }
}
