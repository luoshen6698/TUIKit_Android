package io.trtc.tuikit.chat.demo.xingdun.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class XingDunIMLoginCoordinatorTest {
    private val original = XingDunIMLoginCoordinator.Login(17, "user", "fixture", "tenant", 2L, "session")
    private var current: XingDunIMLoginCoordinator.Login? = original
    private val deadlines = mutableListOf<() -> Unit>()
    private val results = mutableListOf<Int>()
    private val coordinator = XingDunIMLoginCoordinator({ current }) { millis, task ->
        assertEquals(30_000L, millis)
        val cancel: () -> Unit = { deadlines.remove(task) }
        deadlines.add(task)
        cancel
    }

    private fun begin(login: XingDunIMLoginCoordinator.Login = original) =
        coordinator.begin(login.sdkAppId, login.userId, login.userSig, login.generation) {
            results.add(it?.code ?: 0)
        }

    @Test fun sharedLoginCompletesAllWaitersOnceAndDoesNotCacheSuccess() {
        val first = checkNotNull(begin())
        repeat(5) { assertNull(begin()) }
        assertEquals(1, deadlines.size)
        coordinator.finish(first, null)
        coordinator.finish(first, XingDunIMLoginCoordinator.Failure(6208))
        assertEquals(List(6) { 0 }, results)
        assertTrue(deadlines.isEmpty())
        val second = checkNotNull(begin())
        assertNotEquals(first, second)
        assertNull(begin())
        coordinator.finish(second, XingDunIMLoginCoordinator.Failure(6208))
        assertEquals(listOf(6208, 6208), results.takeLast(2))
        assertTrue(deadlines.isEmpty())
        assertFalse(original.toString().contains(original.userSig))
    }

    @Test fun changedCredentialTenantAccountOrLoginNeverInheritsThePriorAttempt() {
        for (replacement in listOf(
            original.copy(userSig = "rotated"), original.copy(userId = "other"),
            original.copy(sdkAppId = 42), original.copy(tenantKey = "another"),
            original.copy(generation = 3L), original.copy(outboxGeneration = "another"),
        )) {
            current = original
            results.clear()
            val stale = checkNotNull(begin())
            val oldTimeout = deadlines.single()
            current = replacement
            val next = checkNotNull(begin(replacement))
            assertEquals(listOf(-1), results)
            oldTimeout()
            coordinator.finish(stale, null)
            coordinator.finish(stale, XingDunIMLoginCoordinator.Failure(6208))
            assertEquals(1, deadlines.size)
            coordinator.finish(next, null)
            assertEquals(listOf(-1, 0), results)
            assertTrue(deadlines.isEmpty())
        }
    }

    @Test fun staleRequestsDoNotDisplaceCurrentLoginAndRotationInvalidatesItsCallback() {
        val ticket = checkNotNull(begin())
        assertNull(begin(original.copy(generation = 1L)))
        assertNull(begin(original.copy(userSig = "obsolete")))
        assertNull(begin(original.copy(userId = "other")))
        assertNull(begin(original.copy(sdkAppId = 42)))
        assertEquals(1, deadlines.size)
        current = original.copy(userSig = "rotated")
        coordinator.finish(ticket, null)
        assertEquals(List(5) { -1 }, results)
        assertTrue(deadlines.isEmpty())
    }

    @Test fun timeoutHasOneDeadlineAndLateCallbacksCannotReleaseTheNextLogin() {
        val stale = checkNotNull(begin())
        assertNull(begin())
        deadlines.single().invoke()
        assertTrue(deadlines.isEmpty())
        assertEquals(listOf(-1, -1), results)
        val retry = checkNotNull(begin())
        coordinator.finish(stale, null)
        assertEquals(1, deadlines.size)
        coordinator.finish(retry, null)
        assertEquals(listOf(-1, -1, 0), results)
    }

    @Test fun logoutRejectsAllWaitersAndDropsCallbacksFromThePreviousLogin() {
        val stale = checkNotNull(begin())
        assertNull(begin())
        current = null
        coordinator.cancel()
        assertTrue(deadlines.isEmpty())
        assertNull(begin())
        current = original.copy(generation = 3L)
        val next = checkNotNull(begin(checkNotNull(current)))
        coordinator.finish(stale, null)
        coordinator.finish(next, null)
        assertEquals(listOf(-1, -1, -1, 0), results)
    }
}
