package com.pillreminder.android.ui

import android.content.Context
import androidx.core.content.edit

/**
 * The automatic POST_NOTIFICATIONS request runs once per install, not on every activity
 * recreation (AND-10). After that the Permissions card's "Fix" button is the way in.
 */
object PermissionPrompt {
    private const val PREFS = "ui"
    private const val KEY_NOTIF_ASKED = "notification_permission_auto_requested"

    /** Pure rule, unit-tested. */
    fun shouldAutoRequest(sdkInt: Int, alreadyAsked: Boolean, granted: Boolean): Boolean =
        sdkInt >= 33 && !alreadyAsked && !granted

    fun alreadyAsked(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_NOTIF_ASKED, false)

    fun markAsked(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { putBoolean(KEY_NOTIF_ASKED, true) }
    }
}
