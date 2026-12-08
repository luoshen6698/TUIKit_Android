package io.trtc.tuikit.chat.demo.xingdun.routing

import android.content.Intent
import androidx.core.content.IntentCompat
import com.xiaomi.mipush.sdk.MiPushMessage

internal fun xiaomiClickExtension(intent: Intent): String? =
    IntentCompat.getSerializableExtra(intent, "key_message", MiPushMessage::class.java)?.extra?.get("ext")
