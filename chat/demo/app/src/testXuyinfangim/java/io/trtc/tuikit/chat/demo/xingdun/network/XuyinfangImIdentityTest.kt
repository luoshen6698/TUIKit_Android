package io.trtc.tuikit.chat.demo.xingdun.network

import com.google.gson.JsonObject
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class XuyinfangImIdentityTest {
    @Test fun sharesDirectoryButReportsActualPackage() {
        val identity = XingDunClientReleaseIdentity.current()
        assertEquals("xuyinfang", identity["app"])
        assertEquals("com.sparuscorp.xuyinfangim", identity["client_package"])
        assertTrue(XingDunClientReleaseIdentity.acceptsBrand(null))
        assertTrue(XingDunClientReleaseIdentity.acceptsBrand("xuyinfang"))
        assertFalse(XingDunClientReleaseIdentity.acceptsBrand("baiyu"))
    }

    @Test fun onlyAcceptsUpdatesForThisPackage() {
        val data = JsonObject().apply {
            addProperty("app", "xingdun")
            addProperty("platform", "android")
            addProperty("has_update", false)
        }
        XingDunClientReleaseIdentity.verifyUpdate(data)
        val latest = JsonObject()
        data.addProperty("has_update", true)
        data.add("latest_version", latest)
        assertThrows(IOException::class.java) { XingDunClientReleaseIdentity.verifyUpdate(data) }
        latest.addProperty("package_name", "com.xuyinfang.app")
        assertThrows(IOException::class.java) { XingDunClientReleaseIdentity.verifyUpdate(data) }
        latest.addProperty("package_name", "com.sparuscorp.xuyinfangim")
        XingDunClientReleaseIdentity.verifyUpdate(data)
    }
}
