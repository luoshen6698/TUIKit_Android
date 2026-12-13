package io.trtc.tuikit.chat.uikit.components.presence

import android.os.Handler
import android.os.SystemClock
import android.os.Looper
import com.tencent.imsdk.v2.*

/** Account-scoped profile cache shared by visible rows and the privacy settings page. */
object StealthProfiles {
    private val main = Handler(Looper.getMainLooper())
    private val manager get() = V2TIMManager.getInstance()
    private val observers = mutableMapOf<Any, Pair<String, (Boolean?) -> Unit>>()
    private val values = mutableMapOf<String, Boolean>()
    private val confirmedAt = mutableMapOf<String, Long>()
    private val maintenance = object : Runnable {
        override fun run() { retry(); if (observers.isNotEmpty()) main.postDelayed(this, 30_000) }
    }
    private val tickets = mutableMapOf<String, Long>()
    private val queued = linkedSetOf<String>()
    private var generation = 0L
    private var nextTicket = 0L
    private var bound = false
    private var connected = true
    private var scope = ""
    private val flush = Runnable {
        if (connected && current()) {
            val ids = queued.filter { id -> observers.values.any { it.first == id } && id !in tickets }
            queued.clear()
            ids.chunked(100).forEach(::fetch)
        }
    }
    private fun current() = scope.isNotBlank() && scope == UserPresenceStore.profileScope()
    private fun queue(id: String) { queued.add(id); main.removeCallbacks(flush); main.post(flush) }
    private fun publish(id: String) {
        observers.values.toList().filter { it.first == id }.forEach { it.second(values[id]) }
    }
    private fun fetch(ids: List<String>) {
        val ticket = ++nextTicket
        ids.forEach { tickets[it] = ticket }
        manager.getUsersInfo(ids, object : V2TIMValueCallback<List<V2TIMUserFullInfo>> {
            override fun onSuccess(rows: List<V2TIMUserFullInfo>?) = complete(rows.orEmpty())
            override fun onError(code: Int, desc: String?) = complete(emptyList())
            private fun complete(rows: List<V2TIMUserFullInfo>) {
                main.post {
                    if (!current()) return@post
                    rows.filter { tickets[it.userID] == ticket }.forEach { row ->
                        val flag = row.customInfo?.get("Stealth")?.decodeToString()
                        when (flag) {
                            "1" -> values[row.userID] = true
                            null, "", "0" -> values[row.userID] = false
                            else -> values.remove(row.userID)
                        }
                        confirmedAt[row.userID] = SystemClock.elapsedRealtime()
                        publish(row.userID)
                    }
                    ids.filter { tickets[it] == ticket }.forEach(tickets::remove)
                }
            }
        })
    }
    private fun changed(rows: List<V2TIMUserFullInfo>) {
        rows.forEach { row ->
            val id = row.userID
            if (id in values || observers.values.any { it.first == id }) {
                tickets.remove(id)
                confirmedAt[id] = SystemClock.elapsedRealtime()
                when (row.customInfo?.get("Stealth")?.decodeToString()) {
                    "1" -> { values[id] = true; publish(id) }
                    "0" -> { values[id] = false; publish(id) }
                    else -> {
                        confirmedAt.remove(id)
                        if (values[id] == false) { values.remove(id); publish(id) }
                        queue(id)
                    }
                }
            }
        }
    }
    private var detach: (() -> Unit)? = null
    private fun bind() {
        if (bound) return
        val epoch = generation
        fun dispatch(action: () -> Unit) { main.post { if (generation == epoch && current()) action() } }
        val sdk = object : V2TIMSDKListener() {
            override fun onSelfInfoUpdated(info: V2TIMUserFullInfo?) = dispatch { if (connected && info != null) changed(listOf(info)) }
            override fun onUserInfoChanged(list: MutableList<V2TIMUserFullInfo>?) = dispatch { if (connected) changed(list.orEmpty()) }
            override fun onConnecting() = dispatch { invalidate(false) }
            override fun onConnectFailed(code: Int, error: String?) = dispatch { invalidate(false) }
            override fun onConnectSuccess() = dispatch { invalidate(true) }
            override fun onKickedOffline() = dispatch { invalidate(false) }
            override fun onUserSigExpired() = dispatch { invalidate(false) }
        }
        val friends = object : V2TIMFriendshipListener() {
            override fun onFriendInfoChanged(list: MutableList<V2TIMFriendInfo>?) =
                dispatch { if (connected) changed(list.orEmpty().mapNotNull { it.userProfile }) }
        }
        manager.addIMSDKListener(sdk)
        V2TIMManager.getFriendshipManager().addFriendListener(friends)
        detach = {
            manager.removeIMSDKListener(sdk)
            V2TIMManager.getFriendshipManager().removeFriendListener(friends)
        }
        bound = true
    }
    private fun invalidate(online: Boolean) {
        connected = online
        values.clear(); confirmedAt.clear(); tickets.clear(); queued.clear()
        observers.values.toList().forEach { (id, callback) -> callback(null); if (online) queue(id) }
    }
    fun reset() {
        generation++
        detach?.invoke(); detach = null; bound = false
        invalidate(false); observers.clear(); scope = ""
        main.removeCallbacks(flush); main.removeCallbacks(maintenance)
    }
    fun observe(owner: Any, id: String, callback: (Boolean?) -> Unit) {
        val active = UserPresenceStore.profileScope()
        if (active != scope) { reset(); scope = active; connected = true }
        if (observers.isEmpty()) main.postDelayed(maintenance, 30_000)
        expire()
        observers[owner] = id to callback
        callback(if (current()) values[id] else null)
        if (current()) { bind(); if (id !in confirmedAt) queue(id) }
    }
    private fun expire() {
        val now = SystemClock.elapsedRealtime()
        for ((id, time) in confirmedAt.toMap()) {
            if (now - time < 120_000) continue
            confirmedAt.remove(id)
            if (values[id] != true || observers.values.none { it.first == id }) {
                values.remove(id); publish(id)
            }
        }
    }
    fun retry() {
        expire()
        if (current() && connected) observers.values.filter { it.first !in confirmedAt }.forEach { queue(it.first) }
    }
    fun release(owner: Any) {
        observers.remove(owner)
        if (observers.isEmpty()) main.removeCallbacks(maintenance)
    }
    fun save(enabled: Boolean, done: (Boolean) -> Unit) {
        val id = manager.loginUser ?: return done(false)
        if (!current() || !connected || id !in values) return done(false)
        val epoch = generation
        val info = V2TIMUserFullInfo().apply {
            customInfo = hashMapOf("Stealth" to (if (enabled) "1" else "0").encodeToByteArray())
        }
        manager.setSelfInfo(info, object : V2TIMCallback {
            override fun onSuccess() = finish(true)
            override fun onError(code: Int, desc: String?) = finish(false)
            private fun finish(ok: Boolean) { main.post {
                if (epoch == generation && current()) { tickets.remove(id); queue(id); done(ok) }
            } }
        })
    }
}
