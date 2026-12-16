package io.trtc.tuikit.chat.uikit.components.messagelist.viewmodel

import org.junit.Assert.*
import org.junit.Test

class MessageRetryCoordinatorTest {
    private val retries = MessageRetryCoordinator()
    private val key = MessageRetryCoordinator.Key("account", "group_test", "failed")
    private class Record(var failed: Boolean = true)
    private val original = Record()
    private val submitted = mutableListOf<Record>()
    private val callbacks = mutableListOf<() -> Unit>()
    private var refreshes = 0
    private var lookups = 0

    private fun retry(record: Record? = original) {
        retries.retry<Record>(key, { _, resolve ->
            lookups++
            resolve(record)
        }, { it.failed }, { _, done -> done(true) }, { value, finish ->
            submitted.add(value)
            callbacks.add(finish)
        }, { refreshes++ })
    }

    @Test fun secondFailureKeepsTheOriginalAndAllowsAnExplicitRetry() {
        retry()
        retry()
        assertEquals(1, lookups)
        assertSame(original, submitted.single())
        callbacks.first()()
        retry()
        assertSame(original, submitted.last())
        assertEquals(2, submitted.size)
        callbacks.first()() // stale duplicate must not release the second attempt
        retry()
        assertEquals(2, submitted.size)
        original.failed = false
        callbacks.last()()
        retry()
        assertEquals(2, submitted.size)
        assertEquals(3, refreshes)
    }

    @Test fun missingAndLateSuccessAreReconciledWithoutResubmission() {
        retry(null)
        retry(Record(failed = false))
        assertTrue(submitted.isEmpty())
        assertEquals(2, refreshes)
    }

    @Test fun duplicateTapAndCallbackDuringLookupCannotResubmit() {
        lateinit var ready: (Record?) -> Unit
        retries.retry<Record>(key, { _, resolve -> ready = resolve }, { it.failed }, { _, done -> done(true) },
            { value, finish -> submitted.add(value); finish() }, { refreshes++ })
        retry()
        assertEquals(0, lookups)
        ready(original)
        ready(original)
        assertEquals(1, submitted.size)
        assertEquals(1, refreshes)
    }

    @Test fun cloudSuccessOrUnknownDoesNotResendEvenWhenLocalStatusIsFailed() {
        lateinit var verified: (Boolean) -> Unit
        retries.retry<Record>(key, { _, resolve -> resolve(original) }, { it.failed },
            { _, done -> verified = done }, { value, _ -> submitted.add(value) }, { refreshes++ })
        retry()
        assertEquals(0, lookups)
        verified(false)
        verified(true)
        assertTrue(submitted.isEmpty())
        assertEquals(1, refreshes)
        retry()
        assertSame(original, submitted.single())
    }

    @Test fun lateLocalSuccessDuringCloudLookupWinsAndThrownSdkErrorDoesNotLockRetry() {
        retries.retry<Record>(key, { _, resolve -> resolve(original) }, { it.failed },
            { _, done -> original.failed = false; done(true) },
            { value, _ -> submitted.add(value) }, { refreshes++ })
        assertTrue(submitted.isEmpty())
        original.failed = true
        retries.retry<Record>(key, { _, resolve -> resolve(original) }, { it.failed },
            { _, _ -> throw IllegalStateException("unavailable") },
            { value, _ -> submitted.add(value) }, { refreshes++ })
        assertEquals(2, refreshes)
        retry()
        assertSame(original, submitted.single())
    }
}
