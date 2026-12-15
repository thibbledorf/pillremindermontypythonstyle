package com.pillreminder.android

import com.pillreminder.android.ui.PermissionPrompt
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** AND-10: the notification permission is requested automatically once, not on every recreation. */
class PermissionPromptTest {
    @Test
    fun asksOnceOnApi33Plus() {
        assertTrue(PermissionPrompt.shouldAutoRequest(sdkInt = 33, alreadyAsked = false, granted = false))
        assertFalse(PermissionPrompt.shouldAutoRequest(sdkInt = 35, alreadyAsked = true, granted = false))
    }

    @Test
    fun neverAsksWhenGrantedOrBelowApi33() {
        assertFalse(PermissionPrompt.shouldAutoRequest(sdkInt = 35, alreadyAsked = false, granted = true))
        assertFalse(PermissionPrompt.shouldAutoRequest(sdkInt = 32, alreadyAsked = false, granted = false))
    }
}
