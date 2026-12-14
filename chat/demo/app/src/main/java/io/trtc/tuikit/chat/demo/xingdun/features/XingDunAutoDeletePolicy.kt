package io.trtc.tuikit.chat.demo.xingdun.features

import java.text.SimpleDateFormat
import java.text.ParsePosition
import java.util.Locale
import com.google.gson.JsonParser

internal object XingDunAutoDeletePolicy {
    val DEFAULT_TTL_SECONDS = listOf(0, 120, 3_600, 86_400, 604_800, 2_592_000, 7_776_000, 31_536_000)

    fun remoteDeletedIDs(encoded: String?): Set<String> = runCatching {
        JsonParser.parseString(encoded.orEmpty()).asJsonArray
            .mapNotNull { element -> element.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString?.trim() }
            .filter(String::isNotBlank).toSet()
    }.getOrDefault(emptySet())

    fun normalizedOptions(values: List<Int>): List<Int> {
        val supported = values.filter { it in DEFAULT_TTL_SECONDS }.distinct()
        return supported.ifEmpty { DEFAULT_TTL_SECONDS }
    }

    fun shouldApplyRemote(currentVersion: Int?, incomingVersion: Int): Boolean =
        incomingVersion > 0 && (currentVersion == null || incomingVersion >= currentVersion)
}
