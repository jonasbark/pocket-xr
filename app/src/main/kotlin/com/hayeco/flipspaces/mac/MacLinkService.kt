package com.hayeco.flipspaces.mac

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import com.hayeco.flipspaces.Log

/**
 * Unreleased (Mac windows in the launcher): keeps the link to the Mac up in the Mac windows' process while the Space
 * runs, even with no Mac window open, so the launcher can list the Mac's windows as tiles ([MacLink] writes them to
 * [MacSharedFiles]). Each agent allows one connection, so the Space's own process cannot ask the Macs itself. Started
 * only once a Mac has been connected, so a phone without one never starts the process.
 */
class MacLinkService : Service() {
    override fun onCreate() {
        super.onCreate()
        Log.i(MacLink.TAG, "the Space is open: the link to the Mac stays up for the launcher's Mac tiles")
        MacLink.attach(this)
    }

    /** Unreleased (Mac apps in the launcher): the Space asks for a Mac app to start ([launch]). */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CLOSE) intent.getIntExtra(EXTRA_WINDOW, -1).takeIf { it >= 0 }?.let {
            Log.i(MacLink.TAG, "closing Mac window $it, asked from the bar")
            MacLink.closeWindow(it)
        }
        // Unreleased (typing in any language): the Space's keyboard typing into the Mac window a Space window shows.
        if (intent?.action == ACTION_TEXT || intent?.action == ACTION_KEY) {
            val id = MacLink.shownIn(intent.getIntExtra(EXTRA_SLOT, -1))
            if (id == null) Log.i(MacLink.TAG, "typing: Mac window ${intent.getIntExtra(EXTRA_SLOT, -1) + 1} shows no Mac window")
            else if (intent.action == ACTION_TEXT) intent.getStringExtra(EXTRA_TEXT)?.let { MacLink.text(id, it) }
            else MacLink.key(id, intent.getIntExtra(EXTRA_KEY, -1).takeIf { it >= 0 } ?: return START_NOT_STICKY, 0)
        }
        if (intent?.action == ACTION_LAUNCH) intent.getStringExtra(EXTRA_BUNDLE)?.let { MacLink.launch(intent.getIntExtra(EXTRA_MAC, 0), it) }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        MacLink.detach()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        /** The Space opened: the link comes up, when a Mac was ever connected. */
        fun start(context: Context) {
            val known = MacSharedFiles.state(context).exists() || java.io.File(context.dataDir, "shared_prefs/mac_link.xml").exists()
            if (!known) return
            runCatching { context.startService(Intent(context, MacLinkService::class.java)) }
                .onFailure { Log.w(MacLink.TAG, "the Mac link could not start for the launcher: ${it.message}") }
        }

        private const val ACTION_LAUNCH = "com.hayeco.flipspaces.mac.LAUNCH"
        private const val EXTRA_BUNDLE = "bundle"
        private const val EXTRA_MAC = "mac"
        private const val ACTION_CLOSE = "com.hayeco.flipspaces.mac.CLOSE"
        private const val ACTION_TEXT = "com.hayeco.flipspaces.mac.TEXT"
        private const val ACTION_KEY = "com.hayeco.flipspaces.mac.KEY"
        private const val EXTRA_SLOT = "slot"
        private const val EXTRA_TEXT = "text"
        private const val EXTRA_KEY = "key"

        /** Unreleased (typing in any language): [text] typed into the Mac window Space window [slot] shows. */
        fun text(context: Context, slot: Int, text: String) {
            runCatching { context.startService(Intent(context, MacLinkService::class.java).setAction(ACTION_TEXT).putExtra(EXTRA_SLOT, slot).putExtra(EXTRA_TEXT, text)) }
                .onFailure { Log.w(MacLink.TAG, "typing into Mac window ${slot + 1} failed: ${it.message}") }
        }

        /** A key (a macOS key code) pressed and let go in the Mac window Space window [slot] shows. */
        fun key(context: Context, slot: Int, macKey: Int) {
            runCatching { context.startService(Intent(context, MacLinkService::class.java).setAction(ACTION_KEY).putExtra(EXTRA_SLOT, slot).putExtra(EXTRA_KEY, macKey)) }
                .onFailure { Log.w(MacLink.TAG, "a key for Mac window ${slot + 1} failed: ${it.message}") }
        }
        private const val EXTRA_WINDOW = "window"

        /** Unreleased (the bar's long press): closes Mac window [id] (a phone id) on its Mac. */
        fun closeWindow(context: Context, id: Int) {
            runCatching { context.startService(Intent(context, MacLinkService::class.java).setAction(ACTION_CLOSE).putExtra(EXTRA_WINDOW, id)) }
                .onFailure { Log.w(MacLink.TAG, "Mac window $id could not be closed: ${it.message}") }
        }

        /** Starts the Mac app [bundle] on Mac [mac] ([com.hayeco.flipspaces.core.mac.MacIds]; the links live in the Mac windows' process). */
        fun launch(context: Context, mac: Int, bundle: String) {
            runCatching { context.startService(Intent(context, MacLinkService::class.java).setAction(ACTION_LAUNCH).putExtra(EXTRA_BUNDLE, bundle).putExtra(EXTRA_MAC, mac)) }
                .onFailure { Log.w(MacLink.TAG, "the Mac app $bundle could not be started: ${it.message}") }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, MacLinkService::class.java)) }
        }
    }
}
