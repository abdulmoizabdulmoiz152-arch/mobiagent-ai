package com.mobiagent.ai.util

/**
 * Guards that keep recovery code from swallowing fatal JVM errors.
 * [OutOfMemoryError], [StackOverflowError], other [VirtualMachineError]s and [ThreadDeath]
 * must propagate; ordinary failures such as [IllegalStateException] or platform
 * [UnsatisfiedLinkError] wrappers may still be reported through the normal UI error path.
 */
object FatalErrors {
    fun isFatal(t: Throwable): Boolean = t is VirtualMachineError || t is ThreadDeath

    fun rethrowIfFatal(t: Throwable) {
        if (isFatal(t)) throw t
    }

    inline fun <T> runCatchingNonFatal(block: () -> T): Result<T> =
        try {
            Result.success(block())
        } catch (t: Throwable) {
            rethrowIfFatal(t)
            Result.failure(t)
        }
}
