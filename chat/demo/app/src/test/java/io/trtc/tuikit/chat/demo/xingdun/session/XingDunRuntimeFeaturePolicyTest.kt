package io.trtc.tuikit.chat.demo.xingdun.session

import com.google.gson.FieldNamingPolicy
import com.google.gson.GsonBuilder
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunBootstrapConfiguration
import io.trtc.tuikit.chat.demo.xingdun.network.XingDunFeatures
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class XingDunRuntimeFeaturePolicyTest {
    @Test
    fun pilotOnlyCallsTheOtherTwoTestMembersInOneTenantAndGroup() {
        val config = "@TGS#qa,xd_xyf01_1,xd_xyf01_2,xd_xyf01_3"
        fun peers(value: String = config, company: String = "xyf01", sdk: Int = 20046728,
                  self: String = "xd_xyf01_2", group: String = "@TGS#qa") =
            XingDunRuntimeFeaturePolicy.pilotPeers(value, company, sdk, self, group)
        org.junit.Assert.assertEquals(listOf("xd_xyf01_1", "xd_xyf01_3"), peers())
        listOf(peers(""), peers(company = "other"), peers(sdk = 1), peers(self = "xd_xyf01_4"),
            peers(group = "other"), peers(config.dropLast(1) + "2"), peers(config + ",xd_xyf01_4"))
            .forEach { org.junit.Assert.assertNull(it) }
    }

    @Test
    fun `retired redpacket ignores a stale enabled bootstrap`() {
        val features = XingDunFeatures(redpacket = true, groupCall = true)

        assertFalse(XingDunRuntimeFeaturePolicy.redpacketEnabled(features))
    }

    @Test
    fun `missing bootstrap values default closed`() {
        val bootstrap = GsonBuilder()
            .setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES)
            .create()
            .fromJson("""{"features":{}}""", XingDunBootstrapConfiguration::class.java)

        assertFalse(bootstrap.features.redpacket)
        assertFalse(bootstrap.features.groupCall)
    }

    @Test
    fun `direct call switches do not enable group calls`() {
        val availability = XingDunRuntimeFeaturePolicy.chatAvailability(
            features = XingDunFeatures(audioCall = true, videoCall = true, groupCall = false),
            isDirectConversation = false,
            isGroupConversation = true,
        )

        assertFalse(availability.audioCall)
        assertFalse(availability.videoCall)
        assertFalse(availability.groupCall)
    }

    @Test
    fun `group call switch enables group call entries independently`() {
        val availability = XingDunRuntimeFeaturePolicy.chatAvailability(
            features = XingDunFeatures(audioCall = false, videoCall = false, groupCall = true),
            isDirectConversation = false,
            isGroupConversation = true,
        )

        assertTrue(availability.audioCall)
        assertTrue(availability.videoCall)
        assertTrue(availability.groupCall)
    }

    @Test
    fun `redpacket stays hidden in supported conversations`() {
        assertFalse(
            XingDunRuntimeFeaturePolicy.chatAvailability(
                XingDunFeatures(redpacket = true),
                isDirectConversation = true,
                isGroupConversation = false,
            ).redpacket,
        )
        assertFalse(
            XingDunRuntimeFeaturePolicy.chatAvailability(
                XingDunFeatures(redpacket = false),
                isDirectConversation = true,
                isGroupConversation = false,
            ).redpacket,
        )
    }
}
