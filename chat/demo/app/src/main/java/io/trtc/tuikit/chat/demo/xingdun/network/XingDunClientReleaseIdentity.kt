package io.trtc.tuikit.chat.demo.xingdun.network

import io.trtc.tuikit.chat.app.BuildConfig
import com.google.gson.JsonObject
import java.io.IOException

/** Public build identity. Distribution channel is never inferred from the device manufacturer. */
internal object XingDunClientReleaseIdentity {
    // The shared Xuyinfang directory has responses predating app_code.
    fun acceptsBrand(code: String?): Boolean = code == BuildConfig.XINGDUN_APP_CODE ||
        (code == null && BuildConfig.XINGDUN_APP_CODE == "xuyinfang")

    fun verifyUpdate(data: JsonObject) {
        // Both packages share the directory, but the original APK cannot upgrade the IM package.
        if (BuildConfig.FLAVOR == "xuyinfang") return
        val latest = data.get("latest_version")?.takeUnless { it.isJsonNull }?.asJsonObject
        if (BuildConfig.FLAVOR == "xuyinfangim") {
            if (data.get("app")?.asString !in setOf("xingdun", BuildConfig.XINGDUN_APP_CODE) ||
                data.get("platform")?.asString != "android" ||
                (latest != null && latest.get("package_name")?.asString != BuildConfig.APPLICATION_ID)) {
                throw IOException("Unexpected Android package for update")
            }
            return
        }
        if (data.get("app")?.asString != BuildConfig.XINGDUN_APP_CODE ||
            data.get("platform")?.asString != "android" ||
            (latest != null && latest.get("app_code")?.asString != BuildConfig.XINGDUN_APP_CODE)) {
            throw IOException("Unexpected version response identity")
        }
    }

    fun current(): Map<String, String> = parameters(BuildConfig.XINGDUN_APP_CODE,
        BuildConfig.XINGDUN_RELEASE_CHANNEL, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE,
        BuildConfig.APPLICATION_ID)

    fun parameters(app: String, channel: String, version: String, build: Int, packageName: String): Map<String, String> {
        require(Regex("^[a-z][a-z0-9_-]{0,31}$").matches(app))
        require(Regex("^[a-z][a-z0-9_-]{0,31}$").matches(channel))
        require(Regex("^[0-9]+\\.[0-9]+\\.[0-9]+(?:[-+][A-Za-z0-9.-]+)?$").matches(version))
        require(build > 0)
        return mapOf("app" to app, "client_platform" to "android", "release_channel" to channel,
            "app_version" to version, "app_build" to build.toString(), "client_package" to packageName)
    }
}
