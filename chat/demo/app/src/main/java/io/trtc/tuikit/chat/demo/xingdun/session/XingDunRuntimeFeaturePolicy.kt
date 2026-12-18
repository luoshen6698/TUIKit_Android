package io.trtc.tuikit.chat.demo.xingdun.session

import io.trtc.tuikit.chat.demo.xingdun.network.XingDunFeatures

internal data class XingDunChatFeatureAvailability(
    val redpacket: Boolean,
    val audioCall: Boolean,
    val videoCall: Boolean,
    val groupCall: Boolean,
)

internal object XingDunRuntimeFeaturePolicy {
    // An empty build setting disables the pilot, independently of normal rollout.
    fun pilotPeers(config: String, company: String, sdk: Int, self: String, group: String?): List<String>? {
        if (company != "xyf01" || sdk != 20046728 || group.isNullOrBlank()) return null
        val fields = config.split(',')
        if (fields.size != 4 || fields.first() != group) return null
        val users = fields.drop(1)
        if (self !in users || users.distinct().size != 3 ||
            users.any { !it.matches(Regex("xd_xyf01_[0-9]+")) }) return null
        return users.filterNot { it == self }
    }

    // Keep historical packet rendering. No creation, claims, account UI or status jobs while retired.
    private const val REDPACKET_AVAILABLE = false
    fun redpacketEnabled(features: XingDunFeatures?): Boolean = REDPACKET_AVAILABLE && features?.redpacket == true

    fun chatAvailability(
        features: XingDunFeatures?,
        isDirectConversation: Boolean,
        isGroupConversation: Boolean,
    ): XingDunChatFeatureAvailability {
        val resolved = features ?: XingDunFeatures()
        val groupCallEnabled = isGroupConversation && resolved.groupCall
        return XingDunChatFeatureAvailability(
            redpacket = (isDirectConversation || isGroupConversation) && redpacketEnabled(resolved),
            audioCall = (isDirectConversation && resolved.audioCall) || groupCallEnabled,
            videoCall = (isDirectConversation && resolved.videoCall) || groupCallEnabled,
            groupCall = groupCallEnabled,
        )
    }
}
