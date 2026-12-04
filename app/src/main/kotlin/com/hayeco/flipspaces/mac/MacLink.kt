package com.hayeco.flipspaces.mac

import android.content.Context
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Handler
import android.os.Looper
import com.hayeco.flipspaces.Log
import com.hayeco.flipspaces.core.mac.MacWindowInfo
import org.json.JSONArray
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Unreleased (Mac windows): the one link to the Mac's WindowCast agent, shared by every Mac window in the `:mac`
 * process ([MacWindowSlots]); the agent sends all windows over one connection (WindowCast's PROTOCOL.md). It holds the
 * Mac's window list, hands each window's pictures to the Space window showing it ([claim]), and connects again after
 * Wi-Fi drops while any Mac window is open.
 */
object MacLink : Connection.Listener {
    const val TAG = "FlipSpaces/Mac"
    const val DEFAULT_PORT = 7777
    private const val RETRY_MS = 2000L
    private const val PING_MS = 2000L

    enum class State { IDLE, CONNECTING, CONNECTED, DOWN }

    /** A Space window showing one Mac window. Calls come on the link's reader thread. */
    interface Sink {
        fun onConfig(pixelW: Int, pixelH: Int, pointW: Float, pointH: Float, codec: Int)
        fun onFrame(keyframe: Boolean, ptsUs: Long, data: ByteArray, offset: Int, length: Int)
        fun onClosed()
    }

    private val main = Handler(Looper.getMainLooper())
    private var appContext: Context? = null
    private var connection: Connection? = null
    private var users = 0

    @Volatile var state = State.IDLE
        private set
    @Volatile var lastError: String? = null
        private set
    @Volatile var windows: List<MacWindowInfo> = emptyList()
        private set
    @Volatile var host: String? = null
        private set
    @Volatile var port: Int = DEFAULT_PORT
        private set

    /** Unreleased (Mac apps in the launcher): the apps installed on the Mac (APPS), asked for once a connection. */
    @Volatile var apps: List<com.hayeco.flipspaces.core.mac.MacAppInfo> = emptyList()
        private set

    /** The Mac's name as its agent says it (AGENT_INFO), else the address. */
    @Volatile var macName: String? = null
        private set

    /** Told on the main thread whenever the state or the window list changes. */
    val listeners = CopyOnWriteArrayList<() -> Unit>()

    private val sinks = ConcurrentHashMap<Int, Sink>()
    private val claims = ConcurrentHashMap<Int, Int>()

    /** A Mac window opened: the link starts, to the Mac last used. */
    fun attach(context: Context) {
        appContext = context.applicationContext
        users++
        if (connection == null) {
            val prefs = prefs(context)
            val saved = prefs.getString(KEY_HOST, null)
            if (saved != null) connect(saved, prefs.getInt(KEY_PORT, DEFAULT_PORT))
        }
    }

    /** A Mac window closed: the link ends with the last one. */
    fun detach() {
        users = (users - 1).coerceAtLeast(0)
        if (users == 0) {
            main.removeCallbacks(retry)
            main.removeCallbacks(ping)
            connection?.close()
            connection = null
            setState(State.IDLE)
        }
    }

    /** Connects to the agent at [host]:[port] and remembers it for next time. */
    fun connect(host: String, port: Int) {
        appContext?.let { prefs(it).edit().putString(KEY_HOST, host).putInt(KEY_PORT, port).apply() }
        if (this.host != host || this.port != port) macName = null
        this.host = host
        this.port = port
        main.removeCallbacks(retry)
        connection?.close()
        val caps = Connection.CAP_UDP or if (hevc) Connection.CAP_HEVC else 0
        val c = Connection(this, caps)
        connection = c
        setState(State.CONNECTING)
        Log.i(TAG, "connecting to the Mac at $host:$port (${if (hevc) "HEVC" else "H.264"}, UDP video)")
        c.connect(host, port)
    }

    /** "Another Mac": the link ends and the Mac is forgotten, so the connect page shows. */
    fun disconnectForNewMac() {
        appContext?.let { prefs(it).edit().remove(KEY_HOST).remove(KEY_PORT).apply() }
        main.removeCallbacks(retry)
        main.removeCallbacks(ping)
        connection?.close()
        connection = null
        host = null
        macName = null
        windows = emptyList()
        setState(State.IDLE)
    }

    /** The Mac windows other Space windows show, by slot: a slot never takes one of these. */
    fun takenExcept(slot: Int): Set<Int> = claims.filterKeys { it != slot }.values.toSet()

    /** [slot] shows Mac window [id]; its pictures go to [sink]. */
    fun claim(slot: Int, id: Int, sink: Sink) {
        claims.put(slot, id)?.takeIf { it != id }?.let { old -> sinks.remove(old); connection?.unsubscribe(old) }
        sinks[id] = sink
        publish()
    }

    /** [slot] shows nothing any more: its window's stream stops (the agent gives the Mac window back its own size). */
    fun release(slot: Int) {
        val id = claims.remove(slot) ?: return
        sinks.remove(id)
        connection?.unsubscribe(id)
        publish()
    }

    fun subscribe(id: Int, boxW: Int, boxH: Int) { connection?.subscribe(id, boxW, boxH) }
    fun viewport(id: Int, boxW: Int, boxH: Int) { connection?.viewport(id, boxW, boxH) }
    fun keyframe(id: Int) { connection?.keyframe(id) }
    fun refresh(id: Int) { connection?.refresh(id) }
    fun pause(id: Int, paused: Boolean) { connection?.pause(id, paused) }
    fun mouse(id: Int, action: Int, x: Float, y: Float, dx: Float = 0f, dy: Float = 0f) { connection?.mouse(id, action, x, y, dx, dy) }
    fun text(id: Int, s: String) { connection?.text(id, s) }
    fun key(id: Int, macKey: Int, modifiers: Int) { connection?.key(id, macKey, modifiers) }
    fun resize(id: Int, wPt: Float, hPt: Float) { connection?.resize(id, wPt, hPt) }
    fun closeWindow(id: Int) { connection?.closeWindow(id) }

    /** Unreleased (Mac apps in the launcher): starts a Mac app; its window then comes in the Mac's window list. */
    fun launch(bundle: String) {
        val c = connection
        if (c == null || state != State.CONNECTED) { Log.i(TAG, "launch $bundle: the Mac is not connected"); return }
        Log.i(TAG, "launch $bundle on the Mac")
        c.launch(bundle)
    }

    // Connection.Listener, on the reader thread.

    override fun onConnected(c: Connection) {
        if (c !== connection) return
        lastError = null
        Log.i(TAG, "connected to the Mac at $host:$port")
        c.list()
        c.listApps()
        main.post { setState(State.CONNECTED); main.removeCallbacks(ping); main.postDelayed(ping, PING_MS) }
    }

    override fun onDisconnected(c: Connection, reason: String) {
        if (c !== connection) return
        Log.i(TAG, "the Mac's link ended: $reason${if (c.closedByUser()) "" else "; trying again in ${RETRY_MS / 1000} s"}")
        lastError = reason
        main.post {
            if (c !== connection) return@post
            windows = emptyList()
            apps = emptyList()
            setState(if (c.closedByUser()) State.IDLE else State.DOWN)
            if (!c.closedByUser() && users > 0) main.postDelayed(retry, RETRY_MS)
        }
    }

    override fun onWindows(c: Connection, json: String) {
        val list = runCatching {
            val arr = JSONArray(json)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                saveIcon(o.optString("bundle"), o.optString("icon"))
                MacWindowInfo(o.getInt("id"), o.optString("app"), o.optString("bundle"), o.optString("title"), o.optDouble("w", 1200.0).toFloat(), o.optDouble("h", 800.0).toFloat())
            }
        }.getOrElse { Log.w(TAG, "the Mac's window list could not be read: ${it.message}"); return }
        Log.i(TAG, "the Mac shares ${list.size} windows")
        main.post { windows = list; changed() }
    }

    override fun onApps(c: Connection, json: String) {
        val list = runCatching {
            val arr = JSONArray(json)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                saveIcon(o.optString("bundle"), o.optString("icon"))
                com.hayeco.flipspaces.core.mac.MacAppInfo(o.optString("bundle"), o.optString("name"))
            }.filter { it.bundle.isNotEmpty() && it.name.isNotEmpty() }
        }.getOrElse { Log.w(TAG, "the Mac's app list could not be read: ${it.message}"); return }
        Log.i(TAG, "the Mac has ${list.size} apps")
        main.post { apps = list; changed() }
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

    override fun onConfig(c: Connection, id: Int, pixelW: Int, pixelH: Int, pointW: Float, pointH: Float, codec: Int) {
        sinks[id]?.onConfig(pixelW, pixelH, pointW, pointH, codec)
    }

    override fun onFrame(c: Connection, id: Int, keyframe: Boolean, ptsUs: Long, data: ByteArray, offset: Int, length: Int) {
        sinks[id]?.onFrame(keyframe, ptsUs, data, offset, length)
    }

    override fun onClosed(c: Connection, id: Int) {
        Log.i(TAG, "Mac window $id closed")
        sinks.remove(id)?.onClosed()
    }

    override fun onAgentInfo(c: Connection, json: String) {
        val name = runCatching { org.json.JSONObject(json).optString("host") }.getOrNull()?.takeIf { it.isNotBlank() }
        main.post { macName = name; changed() }
    }

    override fun initialProfile(c: Connection): IntArray =
        intArrayOf(if (Connection.looksLikeTailscale(host ?: "")) Connection.NET_REMOTE_WIFI else Connection.NET_LAN, 0)

    private val retry = Runnable { host?.let { if (users > 0) connect(it, port) } }

    private val ping = object : Runnable {
        override fun run() {
            val c = connection ?: return
            if (!c.isOpen()) return
            c.ping()
            main.postDelayed(this, PING_MS)
        }
    }

    private fun setState(s: State) {
        state = s
        changed()
    }

    private fun changed() {
        listeners.forEach { it() }
        publish()
    }

    /**
     * What the Space shows as launcher tiles: the Mac's windows while it is connected, and which slot shows which
     * ([com.hayeco.flipspaces.core.mac.MacShared]). Written whole and renamed into place, so the Space never reads half.
     */
    private fun publish() {
        val ctx = appContext ?: return
        val shared = com.hayeco.flipspaces.core.mac.MacShared(state == State.CONNECTED, macName ?: host ?: "", windows, HashMap(claims), apps)
        runCatching {
            val file = MacSharedFiles.state(ctx)
            val tmp = java.io.File(file.parentFile, file.name + ".tmp")
            tmp.writeText(shared.encode())
            tmp.renameTo(file)
        }
    }

    private val hevc: Boolean by lazy {
        runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { !it.isEncoder && it.supportedTypes.any { t -> t.equals(MediaFormat.MIMETYPE_VIDEO_HEVC, true) } }
        }.getOrDefault(false)
    }

    private fun prefs(context: Context) = context.getSharedPreferences("mac_link", Context.MODE_PRIVATE)
    private const val KEY_HOST = "host"
    private const val KEY_PORT = "port"
}
