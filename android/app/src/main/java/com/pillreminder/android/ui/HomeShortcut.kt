package com.pillreminder.android.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.core.graphics.drawable.toBitmap
import com.pillreminder.android.R

/**
 * "Add to home screen" in Settings (Duck 2026-12-15): a pinned shortcut to the app, because
 * Samsung adds no launcher icon when the app is installed over adb. The rules are pure so
 * they are unit-tested; [request] is the only part that calls Android.
 */
object HomeShortcut {
    const val LABEL = "Add to home screen"
    const val UNSUPPORTED_MESSAGE = "This launcher does not support adding shortcuts."
    const val REQUESTED_MESSAGE = "Confirm the shortcut on your home screen."
    const val SHORTCUT_ID = "pill_reminder_home"

    /** The activity the shortcut opens: the launcher activity in AndroidManifest.xml. */
    val TARGET_ACTIVITY: String = MainActivity::class.java.name

    /** Message after the button: [requested] is false when the launcher cannot pin shortcuts. */
    fun message(requested: Boolean): String = if (requested) REQUESTED_MESSAGE else UNSUPPORTED_MESSAGE

    /**
     * Asks the launcher to pin the shortcut. Returns false (show [UNSUPPORTED_MESSAGE]) if the
     * launcher does not support it or refuses the request.
     */
    fun request(context: Context): Boolean {
        if (!ShortcutManagerCompat.isRequestPinShortcutSupported(context)) return false
        return try {
            val intent = Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(ComponentName(context.packageName, TARGET_ACTIVITY))
            val info = ShortcutInfoCompat.Builder(context, SHORTCUT_ID)
                .setShortLabel(context.getString(R.string.app_name))
                .setIcon(launcherIcon(context))
                .setIntent(intent)
                .build()
            ShortcutManagerCompat.requestPinShortcut(context, info, null)
        } catch (e: Exception) {
            Log.w("HomeShortcut", "Pin shortcut request failed: ${e.message}")
            false
        }
    }

    /** The app's current launcher icon (whatever android:icon points to); no new icon. */
    private fun launcherIcon(context: Context): IconCompat {
        val drawable = context.packageManager.getApplicationIcon(context.applicationInfo)
        return IconCompat.createWithBitmap(drawable.toBitmap(ICON_PX, ICON_PX))
    }

    private const val ICON_PX = 192
}
