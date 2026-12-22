package io.trtc.tuikit.chat.uikit.components.messagelist.viewmodel

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.trtc.tuikit.atomicxcore.api.CompletionHandler
import io.trtc.tuikit.atomicxcore.api.conversation.ConversationType
import io.trtc.tuikit.atomicxcore.api.message.*
import io.trtc.tuikit.chat.uikit.R
import io.trtc.tuikit.chat.uikit.components.messagelist.adapter.MessageListAdapter
import io.trtc.tuikit.chat.uikit.components.messagelist.config.ChatMessageListConfig
import io.trtc.tuikit.chat.uikit.components.messagelist.ui.MessageListView
import io.trtc.tuikit.chat.uikit.components.search.viewmodel.SearchMessageVisibility
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File

/** Opt-in, offline device regression. No customer identity, saved session or network is required. */
class MessageHistoryDeviceActivity : AppCompatActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var status: TextView
    private lateinit var container: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        check(packageName == "com.xuyinfang.app.continuityqa")
        status = TextView(this).apply { textSize = 16f; setPadding(24, 28, 24, 28) }
        container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(status)
            keepScreenOn = true
        }
        setContentView(container)
        SearchMessageVisibility.setSessionProvider { "local-history-fixture" }
        SearchMessageVisibility.setDeletedProvider { _, id -> id == "row-145" }
        scope.launch {
            try {
                for (kind in listOf(ConversationType.C2C, ConversationType.GROUP)) {
                    val source = Source(kind, createImage())
                    runCases(source)
                }
                report("PASS C2C + GROUP")
            } catch (failure: Throwable) {
                if (!isActive) throw failure
                report("FAIL " + failure.message)
                Log.e(TAG, "failed", failure)
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun createImage(): String {
        val file = File(cacheDir, "fixture.png")
        val bitmap = Bitmap.createBitmap(180, 128, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.rgb(57, 148, 135))
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        return file.absolutePath
    }

    private fun report(message: String) {
        status.text = message
        Log.i(TAG, message)
    }

    private suspend fun runCases(source: Source) {
        val kind = source.kind
        report("$kind / delayed first page")
        source.end = 40
        source.holdFirst = true
        val screen = open(source)
        await("first page requested") { source.pending != null }
        source.end = 140
        source.broadcast((41..140).toList() + listOf(48, 89, 140))
        await("arrival during first page") { screen.rows().contains("row-140") }
        source.pending!!.invoke()
        await("first page completed") { screen.model.initialMessageLoadResult.value == true }
        screen.loadToStart()
        screen.verify(140, "burst")

        // Leave a gap larger than five pages and deliver the latest page before reconnecting.
        source.online = false
        source.end = 277
        val attempts = source.failed
        check(!screen.model.reconcileHistory())
        check(source.failed > attempts)
        source.broadcast((258..277).toList())
        await("latest page received") { "row-277" in screen.rows() }
        check("row-208" !in screen.rows())
        source.online = true
        check(screen.model.reconcileHistory())
        screen.verify(277, "reconnected")
        screen.close()

        // Recreate the reported gap with both sides already visible, then recover the middle.
        source.end = 20
        val old = open(source)
        await("old page") { old.rows().size == 20 }
        source.end = 57
        old.view.visibility = View.INVISIBLE
        source.broadcast((38..57).toList())
        await("gap") { old.rows().size == 40 }
        check("row-32" !in old.rows())
        // Let the actual view resume trigger recovery without explicitly calling the model.
        old.view.visibility = View.VISIBLE
        old.verify(57, "old-gap")
        old.close()

        val reopened = open(source)
        await("reopened") { reopened.model.initialMessageLoadResult.value == true }
        reopened.loadToStart()
        reopened.verify(57, "reopened")
        if (kind == ConversationType.C2C) reopened.close()
    }

    private fun open(source: Source): Screen {
        val id = if (source.kind == ConversationType.C2C) "c2c_fixture" else "group_fixture"
        val config = ChatMessageListConfig().apply {
            isGroupCallEnabled = false
            isShowReadReceipt = false
        }
        val live = source.store()
        val view = MessageListView(this)
        // Register under the host view's normal key, retaining the production binding and adapter.
        val key = "${MessageListViewModel::class.java.name}:${System.identityHashCode(view)}:$id:"
        val factory = object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T = modelClass.cast(
                MessageListViewModel(
                    live, id, messageListConfig = config, enableMediaPreviewBoundaryLoading = false,
                    pageStoreFactory = { source.store() }
                )
            )!!
        }
        val model = ViewModelProvider(this, factory).get(key, MessageListViewModel::class.java)
        view.setup(id, config)
        check(view.messageStore() === model.messageListStore)
        container.addView(view, LinearLayout.LayoutParams(-1, 0, 1f))
        return Screen(source, view, model)
    }

    private inner class Screen(
        val source: Source, val view: MessageListView, val model: MessageListViewModel
    ) {
        val list = view.findViewById<RecyclerView>(R.id.message_list_recycler_view)
        val adapter = list.adapter as MessageListAdapter
        fun rows() = adapter.currentList.map { it.msgID }

        suspend fun loadToStart() {
            while (model.hasMoreOlderMessage.value) {
                val done = CompletableDeferred<Boolean>()
                model.loadMoreOlderMessage(object : CompletionHandler {
                    override fun onSuccess() { done.complete(true) }
                    override fun onFailure(code: Int, desc: String) { done.complete(false) }
                })
                check(withTimeout(3000) { done.await() })
            }
        }

        suspend fun verify(count: Int, phase: String) {
            val expected = (count downTo 1).filterNot { it == 145 || it == 149 }.map { "row-$it" }
            await("$phase count=${expected.size}") { rows().size >= expected.size }
            val actual = rows()
            check(actual == expected) { "$phase ${actual.size}/${expected.size} first diff=${expected.indices.firstOrNull { actual[it] != expected[it] }}" }
            check(adapter.currentList.first { it.msgID == "row-32" }.messageType == MessageType.IMAGE)
            check(adapter.currentList.first { it.msgID == "row-38" }.quoteInfo?.msgID == "row-36")
            // Inspect actual laid-out rows, including the attachment and quoted reply.
            val visible = mutableSetOf<Int>()
            val layout = list.layoutManager as LinearLayoutManager
            while (visible.size < actual.size) {
                val position = actual.indices.first { it !in visible }
                layout.scrollToPositionWithOffset(position, 0)
                await("render $phase $position") {
                    for (i in 0 until list.childCount) {
                        val row = list.getChildAt(i)
                        val index = list.getChildAdapterPosition(row)
                        if (index in actual.indices && row.getGlobalVisibleRect(Rect())) visible.add(index)
                    }
                    position in visible
                }
            }
            check(actual == rows())
            report("${source.kind} $phase displayed=${visible.size}/${expected.size} distinct=${actual.distinct().size} pages=${source.requests}")
            layout.scrollToPositionWithOffset(actual.indexOf("row-32"), 0)
            delay(450)
        }

        fun close() {
            container.removeView(view)
            viewModelStore.clear()
            source.stores.clear()
        }
    }

    private suspend fun await(step: String, ready: () -> Boolean) {
        check(withTimeoutOrNull(6000) { while (!ready()) delay(20); true } == true) { step }
    }

    private class Source(val kind: ConversationType, image: String) {
        // Every SDK store receives the live callbacks, including one with a request in flight.
        val stores = mutableListOf<Store>()
        fun store() = Store(this).also(stores::add)
        fun broadcast(ids: List<Int>) = stores.toList().forEach { it.receive(ids) }

        var online = true
        var end = 0
        var requests = 0
        var failed = 0
        var holdFirst = false
        var pending: (() -> Unit)? = null
        val messages = (1..277).map { number ->
            val attachment = number == 32
            MessageInfo(
                msgID = "row-$number", timestamp = 1797900000L + number / 2, sequence = number.toLong(),
                conversationType = kind, isSentBySelf = number % 2 == 0,
                from = MessageSenderInfo(userID = "fixture", nickname = "QA"),
                status = if (number == 149) MessageStatus.REVOKED else MessageStatus.SEND_SUCCESS,
                revokeReason = if (number == 149) "XingDun auto-delete expiry" else "",
                messageType = if (attachment) MessageType.IMAGE else MessageType.TEXT,
                messagePayload = if (attachment) ImageMessagePayload(
                    originalImagePath = image, originalImageWidth = 180, originalImageHeight = 128
                ) else TextMessagePayload(text = "$kind #$number"),
                quoteInfo = if (number == 38) MessageQuoteInfo(
                    msgID = "row-36", sequence = 36L, status = MessageStatus.SEND_SUCCESS,
                    messageType = MessageType.TEXT, messagePayload = TextMessagePayload(text = "$kind #36")
                ) else null
            )
        }
    }

    private class Store(val source: Source) : MessageListStore() {
        private val rows = MutableStateFlow(emptyList<MessageInfo>())
        private val older = MutableStateFlow(false)
        override val state = MessageListState(rows, older, MutableStateFlow(false), MutableStateFlow(emptyList()))
        override val messageEventFlow = MutableSharedFlow<MessageEvent>(extraBufferCapacity = 512)

        fun receive(ids: List<Int>) {
            val incoming = ids.map { source.messages[it - 1] }
            rows.value += incoming
            for (item in incoming) check(messageEventFlow.tryEmit(MessageEvent.OnReceiveNewMessage(item)))
        }

        override fun loadMessages(option: MessageLoadOption?, completion: CompletionHandler?) {
            deliver(source.end, true, completion)
        }

        override fun loadOlderMessages(completion: CompletionHandler?) {
            deliver(rows.value.first().sequence!!.toInt() - 1, false, completion)
        }

        private fun deliver(end: Int, initial: Boolean, completion: CompletionHandler?) {
            source.requests++
            if (!source.online) {
                source.failed++
                completion?.onFailure(-1, "fixture disconnected")
                return
            }
            val start = (end - 20).coerceAtLeast(0)
            val apply: () -> Unit = {
                older.value = start > 0
                rows.value = source.messages.subList(start, end) + if (initial) emptyList() else rows.value
                completion?.onSuccess()
            }
            if (initial && source.holdFirst) {
                source.holdFirst = false
                source.pending = apply
            } else apply()
        }

        override fun loadNewerMessages(completion: CompletionHandler?) = error("unexpected newer")
        override fun sendMessageReadReceipts(messageList: List<MessageInfo>, completion: CompletionHandler?) = Unit
        override fun deleteMessages(messageList: List<MessageInfo>, completion: CompletionHandler?) = error("unexpected delete")
        override fun forwardMessages(messageList: List<MessageInfo>, option: ForwardMessageOption,
                                     conversationID: String, completion: CompletionHandler?) = error("unexpected forward")
    }

    companion object { private const val TAG = "HistoryDevice" }
}
