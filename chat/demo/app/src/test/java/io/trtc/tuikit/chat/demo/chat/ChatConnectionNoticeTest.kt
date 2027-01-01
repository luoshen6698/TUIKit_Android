package io.trtc.tuikit.chat.demo.chat

import io.trtc.tuikit.chat.app.R
import io.trtc.tuikit.chat.demo.xingdun.session.XingDunIMConnection.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatConnectionNoticeTest {
    private suspend fun until(ready: () -> Boolean) = withTimeout(2_000) {
        while (!ready()) yield()
    }

    @Test fun startupDoesNotClaimDisconnectionAndSuccessClearsTheNotice() = runBlocking {
        val connection = MutableStateFlow(CONNECTING)
        val grace = CompletableDeferred<Unit>()
        val shown = mutableListOf<Int?>()
        val job = launch { observeChatConnection(connection, { grace.await() }, { shown.add(it) }) }
        until { connection.subscriptionCount.value > 0 }
        assertEquals(emptyList<Int?>(), shown)
        grace.complete(Unit)
        until { shown.size == 1 }
        connection.value = OFFLINE
        until { shown.size == 2 }
        connection.value = ONLINE
        until { shown.size == 3 }
        assertEquals(listOf(R.string.xingdun_im_connecting_notice, R.string.xingdun_im_disconnected_notice, null), shown)
        job.cancelAndJoin()
    }

    @Test fun aShortInterruptionNeverShowsABanner() = runBlocking {
        val connection = MutableStateFlow(ONLINE)
        val grace = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val shown = mutableListOf<Int?>()
        val job = launch { observeChatConnection(connection, { started.complete(Unit); grace.await() }, { shown.add(it) }) }
        until { shown.size == 1 }
        connection.value = OFFLINE
        until { started.isCompleted }
        connection.value = ONLINE
        until { shown.size == 2 }
        grace.complete(Unit)
        job.cancelAndJoin()
        assertEquals(listOf(null, null), shown)
    }

    @Test fun repeatedAttemptsDoNotResetTheTimerOrFlashBetweenMessages() = runBlocking {
        val connection = MutableStateFlow(ONLINE)
        val grace = CompletableDeferred<Unit>()
        var starts = 0
        val shown = mutableListOf<Int?>()
        val job = launch { observeChatConnection(connection, { starts++; grace.await() }, { shown.add(it) }) }
        until { shown.size == 1 }
        connection.value = OFFLINE
        until { starts == 1 }
        connection.value = CONNECTING
        yield()
        grace.complete(Unit)
        until { shown.size == 2 }
        connection.value = OFFLINE
        yield()
        connection.value = CONNECTING
        yield()
        connection.value = ONLINE
        until { shown.size == 3 }
        job.cancelAndJoin()
        assertEquals(1, starts)
        assertEquals(listOf(null, R.string.xingdun_im_disconnected_notice, null), shown)
    }

    @Test fun enteringAnOfflineChatShowsTheExistingWarning() = runBlocking {
        val connection = MutableStateFlow(OFFLINE)
        val shown = mutableListOf<Int?>()
        val job = launch { observeChatConnection(connection, {}, { shown.add(it) }) }
        until { shown.isNotEmpty() }
        connection.value = ONLINE
        until { shown.size == 2 }
        job.cancelAndJoin()
        assertEquals(listOf(R.string.xingdun_im_disconnected_notice, null), shown)
    }
}
