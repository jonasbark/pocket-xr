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
