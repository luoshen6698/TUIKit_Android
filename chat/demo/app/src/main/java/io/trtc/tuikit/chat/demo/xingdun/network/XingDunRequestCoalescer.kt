package io.trtc.tuikit.chat.demo.xingdun.network

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Share only equivalent in-flight work. Keys always include the tenant and login generation.
 * Completion, failure and cancellation all release a key. A write is never replayed here. */
internal class XingDunRequestCoalescer<K, V> {
    private val requests = mutableMapOf<K, CompletableDeferred<V>>()

    suspend fun run(key: K, request: suspend () -> V): V {
        currentCoroutineContext().ensureActive()
        val own = CompletableDeferred<V>()
        val pending = synchronized(requests) { requests.getOrPut(key) { own } }
        if (pending !== own) {
            try { return pending.await() }
            catch (error: CancellationException) {
                currentCoroutineContext().ensureActive()
                throw IllegalStateException("Shared request was cancelled", error)
            }
        }
        try {
            val value = request()
            own.complete(value)
            return value
        } catch (error: Throwable) {
            own.completeExceptionally(error)
            throw error
        } finally {
            synchronized(requests) { requests.remove(key) }
        }
    }
}
