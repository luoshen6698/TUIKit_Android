package io.trtc.tuikit.chat.demo.xingdun.network

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class XingDunGroupMemberPagerTest {
    private val invalid = "Incomplete member list"

    @Test fun moreThanOneHundredPagesAreReturnedInServerOrder() = runBlocking {
        val total = 20_003
        var calls = 0
        val members = XingDunGroupMemberPager.loadAll(invalid) { number ->
            assertEquals(++calls, number)
            val start = (number - 1) * 200
            val rows = (start until minOf(start + 200, total)).map { XingDunGroupMember(userId = "u$it") }
            XingDunGroupMemberPage(total = total, list = rows, page = number)
        }
        assertEquals(101, calls)
        assertEquals((0 until total).map { "u$it" }, members.map { it.userId })
    }

    @Test fun shortPagesContinueUntilTotalWithoutAnExtraRequest() = runBlocking {
        val pages = listOf(page(1, 4, "a"), page(2, 4, "b", "c"), page(3, 4, "d"))
        val members = XingDunGroupMemberPager.loadAll(invalid) { pages[it - 1] }
        assertEquals(listOf("a", "b", "c", "d"), members.map { it.userId })
    }

    @Test fun emptyRosterRequiresAnEmptyFirstPageWithZeroTotal() {
        val members = runBlocking {
            XingDunGroupMemberPager.loadAll(invalid) {
                assertEquals(1, it)
                page(1, 0)
            }
        }
        assertEquals(0, members.size)
        assertInvalid(page(1, -1))
        assertInvalid(page(1, 0, "a"))
        assertInvalid(page(1, 1))
    }

    @Test fun missingPagesWrongPageNumbersAndChangingTotalsFailTheWholeLoad() {
        val first = page(1, 2, "a")
        assertInvalid(page(2, 1, "a"))
        assertInvalid(first, page(2, 2))
        assertInvalid(first, page(1, 2, "b"))
        assertInvalid(first, page(3, 2, "b"))
        assertInvalid(first, page(2, 1))
        assertInvalid(first, page(2, 3, "b", "c"))
        assertInvalid(first, page(2, 2, "b", "c"))
    }

    @Test fun missingAndDuplicateIdsFailEvenWhenThePageAlsoContainsNewMembers() {
        assertInvalid(page(1, 2, "a", " "))
        assertInvalid(page(1, 2, "a", "a"))
        assertInvalid(page(1, 2, "a"), page(2, 2, "a"))
        assertInvalid(page(1, 3, "a"), page(2, 3, "a", "b"))
    }

    @Test fun fetchErrorsArePropagatedWithoutReturningThePartialRoster() {
        val offline = IOException("offline")
        val failure = assertThrows(IOException::class.java) {
            runBlocking {
                XingDunGroupMemberPager.loadAll(invalid) {
                    if (it == 1) page(1, 2, "a") else throw offline
                }
            }
        }
        assertEquals(offline.message, failure.message)
    }

    private fun page(number: Int, total: Int, vararg ids: String) = XingDunGroupMemberPage(
        total = total,
        list = ids.map { XingDunGroupMember(userId = it) },
        page = number,
    )

    private fun assertInvalid(vararg pages: XingDunGroupMemberPage) {
        val failure = assertThrows(IllegalStateException::class.java) {
            runBlocking { XingDunGroupMemberPager.loadAll(invalid) { pages[it - 1] } }
        }
        assertEquals(invalid, failure.message)
    }
}
