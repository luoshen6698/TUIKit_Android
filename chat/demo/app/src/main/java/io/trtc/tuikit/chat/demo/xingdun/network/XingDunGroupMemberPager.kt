package io.trtc.tuikit.chat.demo.xingdun.network

/** Loads the complete tenant-authoritative member list from the paged team endpoint. */
internal object XingDunGroupMemberPager {
    private const val PAGE_SIZE = 200

    suspend fun loadAll(
        client: XingDunApiClient,
        session: XingDunStoredSession,
        groupID: String,
        invalidPaginationMessage: String,
    ): List<XingDunGroupMember> = loadAll(invalidPaginationMessage) { pageNumber ->
        client.get(
            session,
            "team/members",
            mapOf(
                "team_id" to groupID,
                "page" to pageNumber.toString(),
                "pageSize" to PAGE_SIZE.toString(),
            ),
            XingDunGroupMemberPage::class.java,
        )
    }

    internal suspend fun loadAll(
        invalidPaginationMessage: String,
        fetchPage: suspend (Int) -> XingDunGroupMemberPage,
    ): List<XingDunGroupMember> {
        val membersByID = linkedMapOf<String, XingDunGroupMember>()
        var pageNumber = 1
        var page = fetchPage(pageNumber)
        val total = page.total
        // A short page can be a server-side limit. Require progress toward one stable total.
        while (true) {
            check(page.page == pageNumber && page.total == total && total >= 0) { invalidPaginationMessage }
            check(page.list.size <= total - membersByID.size) { invalidPaginationMessage }
            page.list.forEach { member ->
                val id = member.userId
                check(!id.isNullOrBlank() && id !in membersByID) { invalidPaginationMessage }
                membersByID[id] = member
            }
            if (membersByID.size == total) return membersByID.values.toList()
            check(page.list.isNotEmpty()) { invalidPaginationMessage }
            pageNumber += 1
            page = fetchPage(pageNumber)
        }
    }
}
