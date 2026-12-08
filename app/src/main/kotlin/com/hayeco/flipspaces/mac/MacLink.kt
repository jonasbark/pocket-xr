package com.hayeco.flipspaces.mac

import android.content.Context
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Handler
import android.os.Looper
import com.hayeco.flipspaces.Log
import com.hayeco.flipspaces.core.mac.MacAppInfo
import com.hayeco.flipspaces.core.mac.MacIds
import com.hayeco.flipspaces.core.mac.MacInfo
import com.hayeco.flipspaces.core.mac.MacShared
import com.hayeco.flipspaces.core.mac.MacWindowInfo
import org.json.JSONArray
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Unreleased (Mac windows): the links to the Macs' WindowCast agents, shared by every Mac window in the `:mac`
 * process ([MacWindowSlots]); each agent sends all its windows over one connection (WindowCast's PROTOCOL.md). It holds
 * the Macs' window lists, hands each window's pictures to the Space window showing it ([claim]), and connects again
 * after Wi-Fi drops while any Mac window is open.
 *
 * Unreleased (two Macs at once, Jonas: "ensure I can tell apart macbook air and macbook pro apps"): one [Peer] per Mac,
 * each with its own connection. Window ids outside this file are phone ids ([MacIds]): the Mac's number and its
 * agent's id in one, so two Macs' windows never mix up.
 */
object MacLink {
    const val TAG = "FlipSpaces/Mac"
    const val DEFAULT_PORT = 7777
    private const val RETRY_MS = 2000L
    private const val PING_MS = 2000L
    private const val MAX_MACS = 20

    enum class State { IDLE, CONNECTING, CONNECTED, DOWN }

    /** A Space window showing one Mac window. Calls come on the link's reader thread. */
    interface Sink {
        fun onConfig(pixelW: Int, pixelH: Int, pointW: Float, pointH: Float, codec: Int)
        fun onFrame(keyframe: Boolean, ptsUs: Long, data: ByteArray, offset: Int, length: Int)
        fun onClosed()
    }

    private val main = Handler(Looper.getMainLooper())
    private var appContext: Context? = null
    private var users = 0
    private var loaded = false

    /** The Macs the phone knows, by number. Main thread only for changes. */
    private val peers = CopyOnWriteArrayList<Peer>()

    /** Whether any Mac is connected; else connecting, down, or idle (no Mac known, or no Mac window open). */
    val state: State
        get() = when {
            peers.any { it.state == State.CONNECTED } -> State.CONNECTED
            peers.any { it.state == State.CONNECTING } -> State.CONNECTING
            peers.any { it.state == State.DOWN } -> State.DOWN
            else -> State.IDLE
        }

    /** Why the link to a Mac that is not connected ended, for the connect page. */
    val lastError: String? get() = peers.firstOrNull { it.state != State.CONNECTED && it.lastError != null }?.lastError

    /** The address of a Mac being connected to, for the connect page. */
    val host: String? get() = (peers.firstOrNull { it.state == State.CONNECTING } ?: peers.firstOrNull())?.host

    /** Every connected Mac's windows, by phone id ([MacIds]). */
    val windows: List<MacWindowInfo> get() = peers.flatMap { it.windows }

    /** Unreleased (Mac apps in the launcher): the apps installed on the connected Macs (APPS), asked for once a connection. */
    val apps: List<MacAppInfo> get() = peers.flatMap { it.apps }

    /** Unreleased (pairing): one Mac's pairing as the connect page shows it; [needsPhone] while the phone's user is to compare. */
    data class Pairing(val mac: Int, val name: String, val code: String, val needsPhone: Boolean)

    /**
     * Unreleased (pairing): the pairing to show, a Mac new to the phone whose code is still to be compared first. The page
     * answers for exactly this one ([confirmPairing] with its [Pairing.mac] and [Pairing.code]).
     */
    val pairing: Pairing?
        get() {
            val p = peers.firstOrNull { it.pairingCode != null && it.pairingFirst && !it.codeAnswered }
                ?: peers.firstOrNull { it.pairingCode != null } ?: return null
            val code = p.pairingCode ?: return null
            return Pairing(p.index, p.name, code, p.pairingFirst && !p.codeAnswered)
        }

    /**
     * Unreleased (pairing): the phone's user says the code shown for Mac [mac] matches the Mac's, or doesn't (which ends
     * that link). Ignored unless that Mac still shows that [code] on the same connection.
     */
    fun confirmPairing(mac: Int, code: String, matches: Boolean) {
        val p = peers.firstOrNull { it.index == mac } ?: return
        val c = p.connection ?: return
        if (p.pairingCode != code || !p.pairingFirst || p.codeAnswered) return
        Log.i(TAG, "pairing with ${p.name}: the phone's user says the codes ${if (matches) "match" else "differ"}")
        p.codeAnswered = true
        c.confirmCode(matches)
        changed()
    }

    /** Unreleased (pairing): a Mac that did not let this phone in, and why; it is not asked again by itself. */
    val refused: Pair<String, String>? get() = peers.firstNotNullOfOrNull { p -> p.refusal?.let { p.name to it } }

    /** The connected Macs' names. */
    val macName: String? get() = peers.filter { it.state == State.CONNECTED }.joinToString(", ") { it.name }.ifEmpty { null }

    /** Every Mac the phone knows. */
    val macs: List<MacInfo> get() = peers.map { MacInfo(it.index, it.name, it.state == State.CONNECTED) }

    /** Told on the main thread whenever the state or the window list changes. */
    val listeners = CopyOnWriteArrayList<() -> Unit>()

    private val sinks = ConcurrentHashMap<Int, Sink>()
    private val claims = ConcurrentHashMap<Int, Int>()

    /** A Mac window opened: the links start, to every Mac known. */
    fun attach(context: Context) {
        appContext = context.applicationContext
        users++
        load(context)
        for (p in peers) if (p.connection == null) p.connect()
    }

    /** A Mac window closed: the links end with the last one. */
    fun detach() {
        users = (users - 1).coerceAtLeast(0)
        if (users == 0) for (p in peers) p.close(State.IDLE)
        lookForMovedMacs()
    }

    /**
     * Connects to the agent at [host]:[port] and remembers it; a Mac known already connects again. Unreleased (a Mac's
     * address changes): a Mac found by its [name] that the phone knows at another address is that Mac, moved, not a new one.
     */
    fun connect(host: String, port: Int, name: String = "") {
        val known = peers.firstOrNull { it.host == host && it.port == port }
            ?: name.takeIf { it.isNotBlank() }?.let { n -> peers.firstOrNull { it.agentName == n } }?.also { it.moveTo(host, port, "picked on the connect page") }
        val p = known ?: run {
            val used = peers.map { it.index }.toSet()
            val index = (0 until MAX_MACS).firstOrNull { it !in used } ?: run { Log.w(TAG, "too many Macs to add $host"); return }
            Peer(index, host, port, "", "").also { peers += it }
        }
        save()
        if (p.state == State.CONNECTED || p.state == State.CONNECTING) return
        p.connect()
    }

    /** "Forget this Mac": its link ends, its windows go, and it is not connected again. */
    fun forget(mac: Int) {
        val p = peers.firstOrNull { it.index == mac } ?: return
        Log.i(TAG, "forgetting the Mac ${p.name}")
        p.close(State.IDLE)
        peers.remove(p)
        claims.entries.removeIf { MacIds.macOf(it.value) == mac }
        sinks.keys.removeIf { MacIds.macOf(it) == mac }
        save()
        changed()
    }

    /** The Mac windows other Space windows show, by slot: a slot never takes one of these. */
    fun takenExcept(slot: Int): Set<Int> = claims.filterKeys { it != slot }.values.toSet()

    /** [slot] shows Mac window [id]; its pictures go to [sink]. */
    fun claim(slot: Int, id: Int, sink: Sink) {
        claims.put(slot, id)?.takeIf { it != id }?.let { old -> sinks.remove(old); on(old) { c, a -> c.unsubscribe(a) } }
        sinks[id] = sink
        publish()
    }

    /** [slot] shows nothing any more: its window's stream stops (the agent gives the Mac window back its own size). */
    fun release(slot: Int) {
        val id = claims.remove(slot) ?: return
        sinks.remove(id)
        on(id) { c, a -> c.unsubscribe(a) }
        publish()
    }

    /** Runs [f] with window [id]'s Mac's connection and the agent's id for it. */
    private inline fun on(id: Int, f: (Connection, Int) -> Unit) {
        val mac = MacIds.macOf(id)
        peers.firstOrNull { it.index == mac }?.connection?.let { f(it, MacIds.agentId(id)) }
    }

    fun subscribe(id: Int, boxW: Int, boxH: Int) = on(id) { c, a -> c.subscribe(a, boxW, boxH) }
    fun viewport(id: Int, boxW: Int, boxH: Int) = on(id) { c, a -> c.viewport(a, boxW, boxH) }
    fun keyframe(id: Int) = on(id) { c, a -> c.keyframe(a) }
    fun refresh(id: Int) = on(id) { c, a -> c.refresh(a) }
    fun pause(id: Int, paused: Boolean) = on(id) { c, a -> c.pause(a, paused) }
    fun mouse(id: Int, action: Int, x: Float, y: Float, dx: Float = 0f, dy: Float = 0f) = on(id) { c, a -> c.mouse(a, action, x, y, dx, dy) }
    fun text(id: Int, s: String) = on(id) { c, a -> c.text(a, s) }
    fun key(id: Int, macKey: Int, modifiers: Int) = on(id) { c, a -> c.key(a, macKey, modifiers) }
    fun resize(id: Int, wPt: Float, hPt: Float) = on(id) { c, a -> c.resize(a, wPt, hPt) }
    fun closeWindow(id: Int) = on(id) { c, a -> c.closeWindow(a) }
    fun keyEvent(id: Int, macKey: Int, modifiers: Int, phase: Int) = on(id) { c, a -> c.keyEvent(a, macKey, modifiers, phase) }
    fun mouse(id: Int, action: Int, x: Float, y: Float, dx: Float, dy: Float, modifiers: Int) = on(id) { c, a -> c.mouse(a, action, x, y, dx, dy, modifiers) }

    /** Unreleased (typing in any language): the Mac window Space window [slot] shows, or null. */
    fun shownIn(slot: Int): Int? = claims[slot]

    /** Unreleased (Mac apps in the launcher): starts a Mac app on Mac [mac]; its window then comes in that Mac's list. */
    fun launch(mac: Int, bundle: String) {
        val p = peers.firstOrNull { it.index == mac }
        val c = p?.connection
        if (p == null || c == null || p.state != State.CONNECTED) { Log.i(TAG, "launch $bundle: Mac $mac is not connected"); return }
        Log.i(TAG, "launch $bundle on ${p.name}")
        c.launch(bundle)
    }

    /** One Mac: its connection, and what its agent said. Its window ids are phone ids ([MacIds]). */
    private class Peer(val index: Int, savedHost: String, savedPort: Int, savedName: String, savedKey: String) : Connection.Listener {
        /** Where the agent is; follows the Mac when its address changes ([moveTo]). */
        @Volatile var host: String = savedHost
        @Volatile var port: Int = savedPort
        var connection: Connection? = null
        /** Unreleased (pairing): the Mac's identity key, base64, as first paired; another key later is refused. */
        @Volatile var macKey: String = savedKey
        /** The code of a first pairing while the Mac waits for Allow. */
        @Volatile var pairingCode: String? = null
        /** The pairing is a first one, so the phone's user compares the code too; [codeAnswered] once they did. */
        @Volatile var pairingFirst = false
        @Volatile var codeAnswered = false
        @Volatile var refusal: String? = null
        val audio = MacAudio { name }
        @Volatile var state = State.IDLE
        @Volatile var lastError: String? = null
        @Volatile var windows: List<MacWindowInfo> = emptyList()
        @Volatile var apps: List<MacAppInfo> = emptyList()
        /** The Mac's name as its agent says it (AGENT_INFO), kept for while it is away; else the address. */
        @Volatile var agentName: String = savedName
        val name: String get() = agentName.ifEmpty { host }

        /** Unreleased (a Mac's address changes): the agent is now at [newHost]:[newPort]; connects there (main thread). */
        fun moveTo(newHost: String, newPort: Int, why: String) {
            if (newHost == host && newPort == port) return
            Log.i(TAG, "$name moved from $host:$port to $newHost:$newPort ($why)")
            host = newHost
            port = newPort
            save()
            if (users > 0 && state != State.CONNECTED) connect()
        }

        fun connect() {
            refusal = null
            main.removeCallbacks(retry)
            connection?.close()
            val caps = Connection.CAP_UDP or Connection.CAP_AUDIO or if (hevc) Connection.CAP_HEVC else 0
            val c = Connection(this, caps)
            connection = c
            become(State.CONNECTING)
            Log.i(TAG, "connecting to the Mac at $host:$port (${if (hevc) "HEVC" else "H.264"}, UDP video)")
            c.connect(host, port)
        }

        fun close(to: State) {
            main.removeCallbacks(retry)
            main.removeCallbacks(ping)
            connection?.close()
            connection = null
            windows = emptyList()
            apps = emptyList()
            pairingCode = null
            audio.release()
            become(to)
        }

        private fun become(s: State) {
            state = s
            changed()
        }

        override fun onConnected(c: Connection) {
            if (c !== connection) return
            lastError = null
            Log.i(TAG, "connected to the Mac at $host:$port")
            c.list()
            c.listApps()
            main.post { become(State.CONNECTED); main.removeCallbacks(ping); main.postDelayed(ping, PING_MS) }
        }

        override fun onDisconnected(c: Connection, reason: String) {
            if (c !== connection) return
            // A Mac that said no would only ask again with every retry: connecting again waits for the user.
            val again = !c.closedByUser() && !c.refused()
            Log.i(TAG, "the link to $name ended: $reason${if (again) "; trying again in ${RETRY_MS / 1000} s" else ""}")
            lastError = reason
            audio.release()
            main.post {
                if (c !== connection) return@post
                windows = emptyList()
                apps = emptyList()
                pairingCode = null
                become(if (c.closedByUser()) State.IDLE else State.DOWN)
                if (again && users > 0) main.postDelayed(retry, RETRY_MS)
            }
        }

        override fun phoneName(): String {
            val ctx = appContext
            val set = ctx?.let { runCatching { android.provider.Settings.Global.getString(it.contentResolver, android.provider.Settings.Global.DEVICE_NAME) }.getOrNull() }
            return set?.takeIf { it.isNotBlank() } ?: "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}"
        }

        override fun knownMacKey(c: Connection): ByteArray? =
            macKey.takeIf { it.isNotEmpty() }?.let { runCatching { android.util.Base64.decode(it, android.util.Base64.NO_WRAP) }.getOrNull() }

        override fun onPairingCode(c: Connection, code: String, first: Boolean) {
            Log.i(TAG, "pairing with $name: the Mac asks for Allow, code $code${if (first) "; the phone compares it too" else ""}")
            main.post { if (c === connection) { pairingFirst = first; codeAnswered = false; pairingCode = code; changed() } }
        }

        override fun onPaired(c: Connection, macKey: ByteArray) {
            val key = android.util.Base64.encodeToString(macKey, android.util.Base64.NO_WRAP)
            Log.i(TAG, "paired with $name: the link is encrypted${if (this.macKey.isEmpty()) " (its key kept for next time)" else ""}")
            main.post {
                pairingCode = null
                if (this.macKey != key) { this.macKey = key; save() }
            }
        }

        override fun onPairingRefused(c: Connection, reason: String) {
            Log.i(TAG, "$name did not let the phone in: $reason")
            refusal = reason
        }

        override fun onAudioFormat(c: Connection, sampleRate: Int, channels: Int) {
            if (c === connection) audio.format(sampleRate, channels)
        }

        override fun onAudio(c: Connection, ptsUs: Long, data: ByteArray, offset: Int, length: Int) {
            if (c === connection) audio.play(data, offset, length)
        }

        override fun onWindows(c: Connection, json: String) {
            val list = runCatching {
                val arr = JSONArray(json)
                (0 until arr.length()).mapNotNull { i ->
                    val o = arr.getJSONObject(i)
                    // An id a phone id cannot hold would land on another Mac's windows: left out.
                    if (!MacIds.fits(o.getInt("id"))) return@mapNotNull null
                    saveIcon(o.optString("bundle"), o.optString("icon"))
                    MacWindowInfo(MacIds.phoneId(index, o.getInt("id")), o.optString("app"), o.optString("bundle"), o.optString("title"),
                        o.optDouble("w", 1200.0).toFloat(), o.optDouble("h", 800.0).toFloat(), index, name)
                }
            }.getOrElse { Log.w(TAG, "the window list of $name could not be read: ${it.message}"); return }
            Log.i(TAG, "$name shares ${list.size} windows")
            main.post { if (c === connection) { windows = list; changed() } }
        }

        override fun onApps(c: Connection, json: String) {
            val list = runCatching {
                val arr = JSONArray(json)
                (0 until arr.length()).map { i ->
                    val o = arr.getJSONObject(i)
                    saveIcon(o.optString("bundle"), o.optString("icon"))
                    MacAppInfo(o.optString("bundle"), o.optString("name"), index)
                }.filter { it.bundle.isNotEmpty() && it.name.isNotEmpty() }
            }.getOrElse { Log.w(TAG, "the app list of $name could not be read: ${it.message}"); return }
            Log.i(TAG, "$name has ${list.size} apps")
            main.post { if (c === connection) { apps = list; changed() } }
        }

        override fun onConfig(c: Connection, id: Int, pixelW: Int, pixelH: Int, pointW: Float, pointH: Float, codec: Int) {
            if (!MacIds.fits(id)) return
            val sink = sinks[MacIds.phoneId(index, id)]
            Log.i(TAG, "window $id of $name: pictures ${pixelW}x$pixelH, codec $codec${if (sink == null) ", no Space window shows it" else ""}")
            sink?.onConfig(pixelW, pixelH, pointW, pointH, codec)
        }

        override fun onFrame(c: Connection, id: Int, keyframe: Boolean, ptsUs: Long, data: ByteArray, offset: Int, length: Int) {
            if (!MacIds.fits(id)) return
            sinks[MacIds.phoneId(index, id)]?.onFrame(keyframe, ptsUs, data, offset, length)
        }

        override fun onClosed(c: Connection, id: Int) {
            if (!MacIds.fits(id)) return
            Log.i(TAG, "window $id of $name closed")
            sinks.remove(MacIds.phoneId(index, id))?.onClosed()
        }

        override fun onAgentInfo(c: Connection, json: String) {
            val got = runCatching { org.json.JSONObject(json).optString("host") }.getOrNull()?.takeIf { it.isNotBlank() } ?: return
            main.post {
                dropDuplicatesOf(this, got)
                if (got == agentName) return@post
                agentName = got
                windows = windows.map { it.copy(macName = got) }
                save()
                changed()
            }
        }

        override fun initialProfile(c: Connection): IntArray =
            intArrayOf(if (Connection.looksLikeTailscale(host)) Connection.NET_REMOTE_WIFI else Connection.NET_LAN, 0)

        private val retry = Runnable { if (users > 0 && peers.contains(this)) connect() }

        private val ping = object : Runnable {
            override fun run() {
                val c = connection ?: return
                if (!c.isOpen()) return
                c.ping()
                main.postDelayed(this, PING_MS)
            }
        }
    }

    /** The Mac app's icon (a 64 px PNG, sent once a connection per app), kept for the launcher's tiles. */
    private fun saveIcon(bundle: String, base64: String) {
        val ctx = appContext ?: return
        if (bundle.isEmpty() || base64.isEmpty()) return
        runCatching {
            val dir = MacSharedFiles.icons(ctx).apply { mkdirs() }
            val png = android.util.Base64.decode(base64, android.util.Base64.DEFAULT)
            val file = java.io.File(dir, com.hayeco.flipspaces.core.mac.MacTile.iconFileName(bundle))
            if (!file.exists() || file.length() != png.size.toLong()) file.writeBytes(png)
        }
    }

    private fun changed() {
        listeners.forEach { it() }
        publish()
        lookForMovedMacs()
    }

    // Unreleased (a Mac's address changes): Wi-Fi hands a Mac another address now and then, and the phone kept knocking
    // at the old one. While a known Mac is away, Bonjour (the agent's `_windowcast._tcp`, named as its AGENT_INFO) says
    // where it went.

    private var finder: MacFinder? = null

    /** Looks on the Wi-Fi only while a Mac window is open and some known Mac isn't connected (main thread). */
    private fun lookForMovedMacs() {
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post { lookForMovedMacs() }; return }
        val ctx = appContext ?: return
        val want = users > 0 && peers.any { it.state != State.CONNECTED && it.agentName.isNotEmpty() }
        if (want && finder == null) {
            finder = MacFinder(ctx) { found -> follow(found) }.also { it.start() }
        } else if (!want && finder != null) {
            finder?.stop()
            finder = null
        }
    }

    private fun follow(found: List<MacFinder.Mac>) {
        for (mac in found) {
            val there = peers.firstOrNull { it.host == mac.address && it.port == mac.port }
            if (there != null) {
                // Known there already: an entry of the same Mac for an old address is left over.
                if (there.state == State.CONNECTED && there.agentName == mac.name) dropDuplicatesOf(there, mac.name)
                continue
            }
            peers.firstOrNull { it.agentName == mac.name && it.state != State.CONNECTED }?.moveTo(mac.address, mac.port, "found by its name on the Wi-Fi")
        }
    }

    /**
     * [p], connected, says it is [name]: another entry of that name the phone keeps for an old address is the same Mac
     * (no key yet, or the same key) and goes. Two Macs of one name with different keys both stay.
     */
    private fun dropDuplicatesOf(p: Peer, name: String) {
        val stale = peers.filter { it !== p && it.agentName == name && it.state != State.CONNECTED && (it.macKey.isEmpty() || it.macKey == p.macKey) }
        for (old in stale) {
            Log.i(TAG, "$name is at ${p.host}:${p.port} now: its old entry for ${old.host}:${old.port} goes")
            forget(old.index)
        }
    }

    /**
     * What the Space shows as launcher tiles: the Macs' windows and apps while connected, and which slot shows which
     * ([com.hayeco.flipspaces.core.mac.MacShared]). Written whole and renamed into place, so the Space never reads half.
     */
    private fun publish() {
        val ctx = appContext ?: return
        val shared = MacShared(state == State.CONNECTED, macName ?: host ?: "", windows, HashMap(claims), apps, macs)
        runCatching {
            val file = MacSharedFiles.state(ctx)
            val tmp = java.io.File(file.parentFile, file.name + ".tmp")
            tmp.writeText(shared.encode())
            tmp.renameTo(file)
        }
    }

    /** The Macs known, from the preferences; the one Mac an older version kept becomes Mac 0. */
    private fun load(context: Context) {
        if (loaded) return
        loaded = true
        val prefs = prefs(context)
        val lines = prefs.getString(KEY_MACS, null)
        if (lines != null) {
            for (line in lines.split('\n')) {
                val f = line.split('\t')
                val index = f.getOrNull(0)?.toIntOrNull() ?: continue
                val host = f.getOrNull(1)?.takeIf { it.isNotEmpty() } ?: continue
                if (peers.none { it.index == index }) peers += Peer(index, host, f.getOrNull(2)?.toIntOrNull() ?: DEFAULT_PORT, f.getOrNull(3).orEmpty(), f.getOrNull(4).orEmpty())
            }
        } else prefs.getString(KEY_HOST, null)?.let { host ->
            peers += Peer(0, host, prefs.getInt(KEY_PORT, DEFAULT_PORT), "", "")
            save()
        }
    }

    private fun save() {
        val ctx = appContext ?: return
        val text = peers.joinToString("\n") { "${it.index}\t${it.host}\t${it.port}\t${it.agentName.replace('\t', ' ').replace('\n', ' ')}\t${it.macKey}" }
        prefs(ctx).edit().putString(KEY_MACS, text).remove(KEY_HOST).remove(KEY_PORT).apply()
    }

    private val hevc: Boolean by lazy {
        runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { !it.isEncoder && it.supportedTypes.any { t -> t.equals(MediaFormat.MIMETYPE_VIDEO_HEVC, true) } }
        }.getOrDefault(false)
    }

    private fun prefs(context: Context) = context.getSharedPreferences("mac_link", Context.MODE_PRIVATE)
    private const val KEY_HOST = "host"
    private const val KEY_PORT = "port"
    private const val KEY_MACS = "macs"
}
