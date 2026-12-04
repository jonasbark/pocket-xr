package com.hayeco.flipspaces.platform

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import com.hayeco.flipspaces.Log
import com.hayeco.flipspaces.MainActivity
import com.hayeco.flipspaces.R

/**
 * Unreleased (local mode): a shortcut on the app's icon (press and hold it) that opens the Space on the phone's own
 * screen, so local mode needs neither glasses nor the trackpad's Home button. It goes through [MainActivity] with
 * [ACTION], which opens it with [AppLauncher.openLocal]. Published at start, so the label follows the phone's language.
 */
object LocalShortcut {
    const val ACTION = "com.hayeco.flipspaces.action.LOCAL_SPACE"
    private const val ID = "local_space"

    fun publish(context: Context) {
        val manager = context.getSystemService(ShortcutManager::class.java) ?: return
        val intent = Intent(context, MainActivity::class.java).setAction(ACTION)
        val shortcut = ShortcutInfo.Builder(context, ID)
            .setShortLabel(context.getString(R.string.local_shortcut))
            .setIcon(Icon.createWithResource(context, R.mipmap.ic_launcher))
            .setIntent(intent)
            .build()
        runCatching { manager.dynamicShortcuts = listOf(shortcut) }
            .onFailure { Log.w("FlipSpaces/Mode", "local mode: the app icon's shortcut was not published: ${it.message}") }
    }
}
