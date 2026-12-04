package com.hayeco.flipspaces.mac

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import com.hayeco.flipspaces.Log

/**
 * Unreleased (Mac windows in the launcher): keeps the link to the Mac up in the Mac windows' process while the Space
 * runs, even with no Mac window open, so the launcher can list the Mac's windows as tiles ([MacLink] writes them to
 * [MacSharedFiles]). The agent allows one connection, so the Space's own process cannot ask the Mac itself. Started
 * only once a Mac has been connected, so a phone without one never starts the process.
 */
class MacLinkService : Service() {
    override fun onCreate() {
        super.onCreate()
        Log.i(MacLink.TAG, "the Space is open: the link to the Mac stays up for the launcher's Mac tiles")
        MacLink.attach(this)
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

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, MacLinkService::class.java)) }
        }
    }
}
