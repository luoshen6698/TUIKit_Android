package io.trtc.tuikit.chat.uikit.components.common

import android.util.Log
import io.trtc.tuikit.atomicxcore.api.CompletionHandler

/** Opt-in local durations only. AtomicX delivers one completion for upload and ACK. */
internal object MediaTiming {
    private const val TAG = "IMMediaTiming"

    fun record(stage: String, start: Long) {
        if (Log.isLoggable(TAG, Log.DEBUG)) {
            Log.d(TAG, "$stage us=${(System.nanoTime() - start) / 1000}")
        }
    }

    fun completion(kind: String, callback: CompletionHandler): CompletionHandler {
        if (!Log.isLoggable(TAG, Log.DEBUG)) return callback
        val start = System.nanoTime()
        return object : CompletionHandler {
            override fun onSuccess() {
                record("$kind-sdk-ack", start)
                callback.onSuccess()
            }
            override fun onFailure(code: Int, desc: String) {
                record("$kind-sdk-failure", start)
                callback.onFailure(code, desc)
            }
        }
    }

    private val arrivals = linkedMapOf<String, Long>()

    private fun enabled(): Boolean {
        if (!Log.isLoggable(TAG, Log.DEBUG)) {
            arrivals.clear()
            return false
        }
        val now = System.nanoTime()
        while (arrivals.isNotEmpty() && now - arrivals.values.first() >= 300_000_000_000L) {
            arrivals.remove(arrivals.keys.first())
        }
        return true
    }

    @Synchronized fun received(id: String) {
        if (!enabled() || id.isEmpty() || arrivals.containsKey(id)) return
        if (arrivals.size >= 64) arrivals.remove(arrivals.keys.first())
        arrivals[id] = System.nanoTime()
    }

    @Synchronized fun bound(id: String, kind: String) {
        if (enabled()) arrivals.remove(id)?.let { record("$kind-receive-bind", it) }
    }
}
