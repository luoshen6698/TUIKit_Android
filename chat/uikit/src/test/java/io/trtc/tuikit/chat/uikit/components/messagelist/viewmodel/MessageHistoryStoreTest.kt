package io.trtc.tuikit.chat.uikit.components.messagelist.viewmodel

import io.trtc.tuikit.atomicxcore.api.CompletionHandler
import io.trtc.tuikit.atomicxcore.api.message.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Test

class MessageHistoryStoreTest {
    private class History {
        var server = listOf<MessageInfo>()
        var hold = false
        var fail = false
        var repeat = false
        var queued: (() -> Unit)? = null
        var count = 0
        var stores = 0
        lateinit var lastPage: Store
        var account = "one"
        val live = Store(this)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        fun open(group: Boolean) = MessageHistoryStore(scope, live, { stores++; Store(this).also { lastPage = it } }, group,
            session = { account }, timeoutMillis = 60)
    }

    private class Store(private val source: History) : MessageListStore() {
        val rows = MutableStateFlow(emptyList<MessageInfo>())
        private val before = MutableStateFlow(false)
        private val after = MutableStateFlow(false)
        override val state = MessageListState(rows, before, after, MutableStateFlow(emptyList()))
        override val messageEventFlow = MutableSharedFlow<MessageEvent>()
        override fun loadMessages(option: MessageLoadOption?, completion: CompletionHandler?) {
            after.value = option?.cursor != null
            load(source.server, true, completion)
        }
        override fun loadOlderMessages(completion: CompletionHandler?) {
            load(source.server.takeWhile { it.msgID != rows.value.first().msgID }, false, completion)
        }
        private fun load(input: List<MessageInfo>, initial: Boolean, completion: CompletionHandler?) {
            source.count++
            if (source.fail) return completion!!.onFailure(-1, "offline")
            val reply: () -> Unit = {
                if (!source.repeat || initial) {
                    before.value = input.size > 20
                    rows.value = input.takeLast(20) + if (initial) emptyList() else rows.value
                }
                completion!!.onSuccess()
            }
            if (!source.hold) reply() else {
                source.hold = false
                source.queued = reply
            }
        }
        override fun loadNewerMessages(completion: CompletionHandler?) = error("unexpected newer")
        override fun sendMessageReadReceipts(messageList: List<MessageInfo>, completion: CompletionHandler?) = Unit
        override fun deleteMessages(messageList: List<MessageInfo>, completion: CompletionHandler?) = error("unexpected delete")
        override fun forwardMessages(messageList: List<MessageInfo>, option: ForwardMessageOption,
                                     conversationID: String, completion: CompletionHandler?) = error("unexpected forward")
    }

    private fun records(range: IntRange) = range.map {
        MessageInfo(msgID = "m$it", sequence = it.toLong(), timestamp = it.toLong() / 2,
            status = MessageStatus.SEND_SUCCESS, messageType = if (it == 32) MessageType.IMAGE else MessageType.TEXT,
            quoteInfo = if (it == 38) MessageQuoteInfo(msgID = "m36", sequence = 36L) else null)
    }

    private fun MessageHistoryStore.ids() = state.messageList.value.map { it.msgID.removePrefix("m").toInt() }

    private fun both(check: suspend History.(MessageHistoryStore) -> Unit) = runBlocking {
        for (group in listOf(false, true)) {
            val source = History()
            try { source.check(source.open(group)) } finally { source.scope.cancel() }
        }
    }

    @Test fun pendingRowsWithoutSDKIDsAreNotCollapsedOnReopen() {
        val rows = List(2) { MessageInfo(msgID = "", timestamp = 8L, status = MessageStatus.SENDING,
            messageType = MessageType.TEXT) }
        assertEquals(2, mergeChatHistory(rows, emptyList(), true).size)
        assertEquals(2, mergeChatHistory(rows.take(1), rows.drop(1), false).size)
    }

    @Test fun nativeLocalIdsRepairOutgoingTimestampSkewAcrossSecondsAndPartialPage() {
        val first = MessageInfo(msgID = "17", timestamp = 410L, isSentBySelf = true, sequence = 33,
            status = MessageStatus.SEND_SUCCESS, messageType = MessageType.TEXT)
        val second = first.copy(msgID = "18", sequence = 12)
        val third = first.copy(msgID = "19", timestamp = 409L)
        val live = listOf(first, second, third)
        val order = DirectTextOrder()
        val merged = mergeChatHistory(listOf(second), live, false)
        assertEquals(listOf(third, second, first), merged)
        assertSame(merged, order.applyTo(merged))
        order.confirm(listOf("17", "18", "19"), listOf(second))
        assertEquals(live, order.applyTo(merged))
        assertEquals(listOf(second), order.applyTo(listOf(second)))
        assertEquals(live, order.applyTo(listOf(second, third, first)))
        order.confirm(listOf("17", "18"), live)
        assertEquals(live, order.applyTo(merged))
        order.confirm(listOf("20", "21"), emptyList())
        assertSame(merged, order.applyTo(merged))
    }

    @Test fun fullerLocalWindowCanFillTheMiddleWithoutMovingUnrelatedRows() {
        val rows = (16..20).map { MessageInfo(msgID = it.toString(), isSentBySelf = true,
            messageType = MessageType.TEXT, status = MessageStatus.SEND_SUCCESS) }
        val order = DirectTextOrder()
        order.confirm(listOf("16", "17", "19"), rows)
        order.confirm(listOf("17", "18", "19", "20"), rows)
        assertEquals(rows, order.applyTo(rows.reversed()))
        order.confirm(listOf("17", "19"), rows)
        assertEquals(rows, order.applyTo(rows.reversed()))
    }

    @Test fun localIdRepairDoesNotAffectOtherSlotsOrOtherChat() {
        val first = MessageInfo(msgID = "07", timestamp = 9L, isSentBySelf = true,
            status = MessageStatus.SEND_SUCCESS, messageType = MessageType.TEXT)
        val second = first.copy(msgID = "08")
        val stable = listOf(first.copy(msgID = "remote", isSentBySelf = false),
            first.copy(msgID = "quote", quoteInfo = MessageQuoteInfo(msgID = "other")),
            first.copy(msgID = "file", messageType = MessageType.FILE), first.copy(msgID = "failed", status = MessageStatus.SEND_FAIL))
        val page = listOf(second) + stable + first
        val order = DirectTextOrder()
        order.confirm(listOf("07", "08") + stable.map { it.msgID }, page)
        assertEquals(listOf(first) + stable + second, order.applyTo(page))
        assertSame(page, DirectTextOrder().applyTo(page))
        assertEquals(stable, order.applyTo(stable))
    }

    @Test fun overlappingCloudPagesDeduplicateEvenBeforeLiveRowsAndRespectGroupSequence() {
        fun row(id: Long, time: Long, status: MessageStatus = MessageStatus.SEND_SUCCESS) =
            MessageInfo(msgID = "m$id", sequence = id, timestamp = time, status = status, messageType = MessageType.TEXT)
        val history = listOf(row(2, 10), row(1, 11), row(2, 10, MessageStatus.SEND_FAIL))
        val cloud = mergeChatHistory(history, emptyList(), true)
        assertEquals(listOf("m1", "m2"), cloud.map { it.msgID })
        assertEquals(MessageStatus.SEND_SUCCESS, cloud.last().status)
        assertEquals(listOf("m2", "m1"), mergeChatHistory(history, emptyList(), false).map { it.msgID })
        val replay = mergeChatHistory(history, listOf(row(2, 10, MessageStatus.REVOKED), row(2, 12)), true)
        assertEquals(MessageStatus.REVOKED, replay.last().status)
    }

    @Test fun lateFirstPageCannotDropBurstAndDuplicates() = both { store ->
        server = records(1..40)
        hold = true
        store.loadMessages()
        live.rows.value = records(41..140) + records(89..91)
        assertEquals((41..140).toList(), store.ids())
        queued!!.invoke()
        store.loadOlderMessages()
        assertEquals((1..140).toList(), store.ids())
        assertEquals("m36", store.state.messageList.value[37].quoteInfo?.msgID)
        assertEquals(MessageType.IMAGE, store.state.messageList.value[31].messageType)
    }

    @Test fun reconnectWalksPastAnEntireLivePageToTrustedHistoryAndRetainsScrolledRows() = both { store ->
        server = records(1..40)
        store.loadMessages()
        store.loadOlderMessages()
        live.rows.value = records(258..277)
        server = records(1..277)
        fail = true
        assertFalse(store.reconcile())
        assertEquals(60, store.ids().size)
        fail = false
        assertTrue(store.reconcile())
        assertEquals((1..277).toList(), store.ids())
        val created = stores
        repeat(5) { assertTrue(store.reconcile()) }
        assertTrue(stores <= created + 1)
    }

    @Test fun initialGapOfSeventeenRepairsThenReopeningPreservesImageQuoteAndOlderPages() = both { store ->
        server = records(1..20)
        store.loadMessages()
        live.rows.value = records(38..57)
        server = records(1..57)
        assertTrue(store.reconcile())
        assertEquals((1..57).toList(), store.ids())
        server = records(1..119)
        store.loadMessages()
        while (store.state.hasOlderMessages.value) store.loadOlderMessages()
        assertEquals((1..119).toList(), store.ids())
    }

    @Test fun initiallyEmptyOrFailedPageWithLiveTailIsNotAContinuityAnchor() = both { store ->
        store.loadMessages()
        live.rows.value = records(81..100)
        server = records(1..100)
        assertTrue(store.reconcile())
        assertEquals((1..100).toList(), store.ids())

        val other = open(true)
        fail = true
        other.loadMessages()
        fail = false
        assertTrue(other.reconcile())
        assertEquals((1..100).toList(), other.ids())
    }

    @Test fun noProgressAndOfflineResponsesDoNotBreakExistingRowsOrLoop() = both { store ->
        server = records(1..20)
        store.loadMessages()
        repeat = true
        server = records(1..120)
        assertFalse(store.reconcile())
        assertEquals(3, count)
        assertEquals((1..20).toList(), store.ids())
        repeat = false
        assertTrue(store.reconcile())
        assertEquals((1..120).toList(), store.ids())
    }

    @Test fun lateReplyCannotOverrideQuoteNavigationOrAnotherSession() = both { store ->
        server = records(1..20)
        store.loadMessages()
        hold = true
        server = records(1..57)
        val request = scope.async { store.reconcile() }
        server = records(7..14)
        store.loadMessages(MessageLoadOption(cursor = server.first(), direction = MessageLoadDirection.BOTH))
        queued!!.invoke()
        assertFalse(request.await())
        assertEquals((7..14).toList(), store.ids())
        assertFalse(store.reconcile())
        store.loadMessages()
        hold = true
        val pending = scope.async { store.reconcile() }
        account = "two"
        queued!!.invoke()
        assertFalse(pending.await())
        live.rows.value = records(58..60)
        assertTrue(store.ids().isEmpty())
    }

    @Test fun lateFirstPageCannotOverwriteRetry() = both { store ->
        server = records(1..20)
        hold = true
        val finished = CompletableDeferred<Boolean>()
        store.loadMessages(null, object : CompletionHandler {
            override fun onSuccess() { finished.complete(true) }
            override fun onFailure(code: Int, desc: String) { finished.complete(false) }
        })
        assertFalse(withTimeout(2_000) { finished.await() })
        server = records(21..40)
        store.loadMessages()
        queued!!.invoke()
        assertEquals((21..40).toList(), store.ids())
    }

    @Test fun deletedOrRevokedRowsCannotComeBackFromAnotherStream() = both { store ->
        server = records(1..20)
        store.loadMessages()
        live.rows.value = records(19..21)
        live.rows.value = listOf(server[18].copy(status = MessageStatus.REVOKED)) + records(21..21)
        assertFalse(20 in store.ids())
        assertEquals(MessageStatus.REVOKED, store.state.messageList.value.first { it.msgID == "m19" }.status)
        server = records(1..80)
        assertTrue(store.reconcile())
        assertFalse(20 in store.ids())
        assertEquals(MessageStatus.REVOKED, store.state.messageList.value.first { it.msgID == "m19" }.status)
    }

    @Test fun expiredOldestRecordDoesNotPreventRecoveringOtherMessages() = both { store ->
        server = records(1..20)
        store.loadMessages()
        server = records(2..57)
        live.rows.value = records(38..57)
        assertTrue(store.reconcile())
        assertEquals((2..57).toList(), store.ids())
    }

    @Test fun neighbouringAnchorAtPageBoundaryDoesNotLoseTheEarliestRecord() = both { store ->
        server = records(1..20)
        store.loadMessages()
        server = records(1..41)
        live.rows.value = records(38..41)
        assertTrue(store.reconcile())
        assertEquals((1..41).toList(), store.ids())
    }

    @Test fun timedOutOlderPageReleasesThePrivateAndGroupPagingLock() = both { store ->
        server = records(1..40)
        store.loadMessages()
        val pager = MessageListPagingController(store, store.state.hasOlderMessages, store.state.hasNewerMessages)
        hold = true
        val reply = CompletableDeferred<Boolean>()
        pager.loadMoreMessages(MessageLoadDirection.OLDER, object : CompletionHandler {
            override fun onSuccess() { reply.complete(true) }
            override fun onFailure(code: Int, desc: String) { reply.complete(false) }
        })
        assertFalse(withTimeout(2000) { reply.await() })
        assertFalse(pager.loadingState.value.isLoadingOlder)
        pager.loadMoreMessages(MessageLoadDirection.OLDER)
        assertEquals((1..40).toList(), store.ids())
        queued!!.invoke()
        val display = MessageListDisplayMapper().map(store.state.messageList.value)
        assertEquals((40 downTo 1).map { "m$it" }, display.map { it.msgID })
    }

    @Test fun activePageAndLiveBothReceiveTheLatestPageButOlderHoleStillRecovers() = both { store ->
        server = records(1..20)
        store.loadMessages()
        lastPage.rows.value += records(38..57)
        live.rows.value = records(38..57)
        server = records(1..57)
        assertTrue(store.reconcile())
        assertEquals((1..57).toList(), store.ids())
    }

    @Test fun clearingHistoryWhileAProbeIsPendingInvalidatesTheOldReply() = both { store ->
        server = records(1..20)
        store.loadMessages()
        val active = lastPage
        server = records(1..57)
        hold = true
        val pending = scope.async { store.reconcile() }
        active.rows.value = emptyList()
        queued!!.invoke()
        assertFalse(pending.await())
        assertTrue(store.ids().isEmpty())
    }
}
