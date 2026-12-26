package io.trtc.tuikit.chat.uikit.components.messageinput.viewmodel

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import io.trtc.tuikit.atomicxcore.api.message.OfflinePushInfo
import io.trtc.tuikit.atomicxcore.api.message.SendMessageOption
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import org.json.JSONObject

// Only the composer plain-text path is losslessly reconstructible. Never persist SDK
// objects, login tokens, grants, paths, or text in database metadata.
internal class SavedText(
    val conversation: String, val text: String, val option: SendMessageOption,
    val id: String = UUID.randomUUID().toString(),
    val created: Long = System.currentTimeMillis()
)

internal interface TextJournal {
    fun save(item: SavedText)
    fun pending(): Flow<SavedText>
    fun claim(id: String): Boolean
    fun finish(id: String, success: Boolean)
    suspend fun review(conversation: String): List<SavedText>
    fun close()
}

internal class TextOutbox(context: Context, namespace: String) :
    SQLiteOpenHelper(context.applicationContext, File(context.noBackupFilesDir, "outgoing-text.db").path, null, 1), TextJournal {
    private val owner = MessageDigest.getInstance("SHA-256").digest(namespace.toByteArray())
        .joinToString("") { "%02x".format(it) }
    private val key by lazy { deviceKey() }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE drafts (seq INTEGER PRIMARY KEY AUTOINCREMENT, owner TEXT NOT NULL, id TEXT UNIQUE NOT NULL, state INTEGER NOT NULL, body BLOB NOT NULL, created INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX byOwner ON drafts(owner, state, seq)")
    }
    override fun onUpgrade(db: SQLiteDatabase, before: Int, after: Int) = error("Unexpected text journal version")

    override fun save(item: SavedText) {
        val value = JSONObject().put("chat", item.conversation).put("text", item.text)
            .put("receipt", item.option.needReadReceipt)
        item.option.offlinePushInfo?.let {
            value.put("title", it.title).put("description", it.description)
                .put("extension", JSONObject(it.extensionInfo.orEmpty()))
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD((owner + item.id).toByteArray())
        val body = cipher.iv + cipher.doFinal(value.toString().toByteArray())
        writableDatabase.insertOrThrow("drafts", null, ContentValues().apply {
            put("owner", owner); put("id", item.id); put("body", body)
            put("created", item.created); put("state", READY)
        })
    }

    // A process may die between this commit and the SDK call. Never replay that
    // boundary automatically: AtomicX has no caller-supplied idempotency key.
    override fun claim(id: String) = writableDatabase.update("drafts", ContentValues().apply { put("state", REVIEW) },
        "owner=? AND id=? AND state=0", arrayOf(owner, id)) == 1

    override fun finish(id: String, success: Boolean) {
        if (success) writableDatabase.delete("drafts", "owner=? AND id=?", arrayOf(owner, id))
        else claim(id)
    }

    override fun pending(): Flow<SavedText> = flow {
        val now = System.currentTimeMillis()
        // Don't post old messages after a long absence or a backwards clock jump.
        writableDatabase.update("drafts", ContentValues().apply { put("state", REVIEW) },
            "owner=? AND state=0 AND (created<? OR created>?)",
            arrayOf(owner, (now - 86400000L).toString(), now.toString()))
        emitAll(read(READY))
    }

    override suspend fun review(conversation: String) = read(REVIEW).filter { it.conversation == conversation }.toList()

    // Acknowledgements can remove earlier rows while we decrypt. Page by stable
    // sequence, never by offset, and release the cursor before emitting a row.
    private fun read(state: Int): Flow<SavedText> = flow {
        var after = 0L
        while (true) {
            val page = readableDatabase.query("drafts", arrayOf("seq", "id", "body", "created"),
                "owner=? AND state=? AND seq>?", arrayOf(owner, state.toString(), after.toString()),
                null, null, "seq ASC", "16").use { rows ->
                buildList {
                    while (rows.moveToNext()) {
                        after = rows.getLong(0)
                        add(Triple(rows.getString(1), rows.getBlob(2), rows.getLong(3)))
                    }
                }
            }
            if (page.isEmpty()) break
            for ((id, body, created) in page) {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, body, 0, 12))
                cipher.updateAAD((owner + id).toByteArray())
                val value = JSONObject(String(cipher.doFinal(body, 12, body.size - 12), Charsets.UTF_8))
                val push = value.optJSONObject("extension")?.let { info ->
                    OfflinePushInfo(value.optString("title"), value.optString("description"),
                        info.keys().asSequence().associateWith { info.get(it) })
                }
                emit(SavedText(value.getString("chat"), value.getString("text"),
                    SendMessageOption(needReadReceipt = value.getBoolean("receipt"), offlinePushInfo = push), id, created))
            }
        }
    }

    private companion object {
        const val READY = 0
        const val REVIEW = 1
        const val ALIAS = "teim.outbox.text.v1"
        @Synchronized fun deviceKey(): SecretKey {
            val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (keys.getKey(ALIAS, null) as? SecretKey)?.let { return it }
            return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
                init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
                generateKey()
            }
        }
    }
}
