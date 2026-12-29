package com.parallelspace.parallel_space

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process

/**
 * Runs in the main host process (`com.parallelspace.parallel_space`).
 *
 * Its authority includes `proxy_content_provider_` so BlackBox's
 * `IActivityManagerProxy$GetContentProvider` routes `:pN` calls straight
 * through Android AMS to this provider, giving guest processes reliable
 * Binder registration back to the host without Unix socket or `/proc` issues.
 */
class CloneBridgeProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (Binder.getCallingUid() != Process.myUid()) return null
        return when (method) {
            "register" -> {
                CloneViewBridge.onGuestRegisteredFromHostProvider(context, extras)
                Bundle().apply {
                    putBoolean("ok", true)
                    putInt("hostPid", Process.myPid())
                    putBinder("hostToken", CloneViewBridge.hostDeathToken())
                }
            }
            "ping" -> Bundle().apply {
                putBoolean("ok", true)
                putInt("hostPid", Process.myPid())
            }
            "log" -> {
                val level = extras?.getString("level")?.takeIf { it.isNotBlank() } ?: "INFO"
                val msg = extras?.getString("msg").orEmpty()
                val ctx = context
                if (ctx != null && msg.isNotBlank()) {
                    ToolboxCrashLog.append(ctx, level, msg)
                }
                Bundle().apply {
                    putBoolean("ok", true)
                }
            }
            else -> null
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0
}
