package io.trtc.tuikit.chat.uikit.components.messageinput.viewmodel

import android.content.Context
import com.tencent.imsdk.BaseConstants
import io.trtc.tuikit.atomicxcore.api.CompletionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * Only an SDK upload failure permits automatic recovery. A generic send timeout,
 * missing acknowledgement or a permission denial never grants a retry.
 *
 * The composer creates a new, exclusive private cache file for each attachment.
 * Persist only an opaque key for that file and login, never a path or user ID.
 * The SDK failed row is the only source of a message to resubmit.
 */
internal class InterruptedFileUploads(
    context: Context,
    private val owner: String,
    private val scope: CoroutineScope,
    private val current: () -> Boolean,
) {
    private val directory = File(context.cacheDir, "documents")
    private val prefs = context.getSharedPreferences("interrupted-file-uploads", Context.MODE_PRIVATE)
    private val changes = MutableStateFlow(0L)
    val revision = changes.asStateFlow()

    init {
        scope.launch {
            withContext(Dispatchers.IO) {
                val expired = prefs.all.filterValues { it !is Long || !recent(it) }
                if (expired.isNotEmpty()) prefs.edit().apply { expired.keys.forEach { remove(it) } }.apply()
            }
            wake()
        }
    }

    fun wake() { changes.value++ }

    fun monitor(fingerprint: String, handler: CompletionHandler): CompletionHandler {
        val started = System.currentTimeMillis()
        return object : CompletionHandler by handler {
            override fun onFailure(code: Int, desc: String) {
                if (uploadFailure(code)) scope.launch {
                    if (!current()) return@launch
                    val recorded = withContext(Dispatchers.IO) {
                        prefs.edit().putLong(fingerprint, started).commit()
                    }
                    if (recorded) wake()
                }
                handler.onFailure(code, desc)
            }
        }
    }

    // Evaluate only on Dispatchers.IO. Cache deletion or a replaced file leaves
    // the failed SDK row untouched. Never submit content inferred from a filename.
    fun fingerprint(conversation: String, path: String): String? = runCatching {
        val file = File(path.removePrefix("file://"))
        if (file.canonicalFile.parentFile != directory.canonicalFile || !file.isFile ||
            !file.canRead() || file.length() !in 1L..FILE_MAX_SIZE.toLong()) return null
        val hash = MessageDigest.getInstance("SHA-256")
        hash.update(ticket(owner, conversation, file.path, file.length(), file.lastModified()).toByteArray())
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buf)
                if (count < 0) break
                hash.update(buf, 0, count)
            }
        }
        hash.digest().joinToString("") { "%02x".format(it) }
    }.getOrNull()

    suspend fun matches(conversation: String, path: String, timestamp: Long): Boolean = withContext(Dispatchers.IO) {
        if (prefs.all.values.none { it is Long && recent(it) && timestampMatches(it, timestamp) }) return@withContext false
        val key = fingerprint(conversation, path) ?: return@withContext false
        val start = prefs.getLong(key, 0)
        recent(start) && timestampMatches(start, timestamp)
    }

    // Claim only after local/remote evidence and permission checks. A crash
    // after this commit leaves the original row available for manual review.
    suspend fun claim(conversation: String, path: String): Boolean = withContext(Dispatchers.IO) {
        if (!hasTickets()) return@withContext false
        val key = fingerprint(conversation, path) ?: return@withContext false
        synchronized(prefs) {
            recent(prefs.getLong(key, 0)) && prefs.edit().remove(key).commit()
        }
    }

    fun hasTickets() = prefs.all.isNotEmpty()

    companion object {
        internal fun uploadFailure(code: Int) = code == BaseConstants.ERR_FILE_TRANS_UPLOAD_FAILED ||
            code == BaseConstants.ERR_SDK_NET_WAIT_SEND_TIMEOUT_NO_NETWORK
        internal fun recent(created: Long, now: Long = System.currentTimeMillis()) = created > 0 && now - created in 0..86_400_000L
        internal fun timestampMatches(start: Long, seconds: Long) =
            seconds > 0 && seconds - start / 1000 in -30..120
        internal fun ticket(owner: String, conversation: String, file: String, size: Long, modified: Long): String {
            val data = listOf(owner, conversation, file, size, modified).joinToString("\u0000")
            return MessageDigest.getInstance("SHA-256").digest(data.toByteArray())
                .joinToString("") { "%02x".format(it) }
        }
    }
}
