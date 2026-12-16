package com.pillreminder.android

import com.pillreminder.android.ui.HomeShortcut
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** "Add to home screen" (Duck 2026-12-15): messages and shortcut target. */
class HomeShortcutTest {
    @Test
    fun labelAndMessagesAreExact() {
        assertEquals("Add to home screen", HomeShortcut.LABEL)
        assertEquals("This launcher does not support adding shortcuts.", HomeShortcut.UNSUPPORTED_MESSAGE)
        assertEquals("Confirm the shortcut on your home screen.", HomeShortcut.REQUESTED_MESSAGE)
    }

    @Test
    fun supportCheckDecidesTheMessage() {
        assertEquals(HomeShortcut.UNSUPPORTED_MESSAGE, HomeShortcut.message(requested = false))
        assertEquals(HomeShortcut.REQUESTED_MESSAGE, HomeShortcut.message(requested = true))
    }

    @Test
    fun shortcutTargetsTheLauncherMainActivity() {
        assertEquals("com.pillreminder.android.ui.MainActivity", HomeShortcut.TARGET_ACTIVITY)
        // The manifest's MAIN/LAUNCHER activity is the one the shortcut opens.
        val manifest = File("src/main/AndroidManifest.xml")
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(manifest)
        val ns = "http://schemas.android.com/apk/res/android"
        val activities = doc.getElementsByTagName("activity")
        var launcher: String? = null
        for (i in 0 until activities.length) {
            val a = activities.item(i) as Element
            val cats = a.getElementsByTagName("category")
            for (j in 0 until cats.length) {
                if ((cats.item(j) as Element).getAttributeNS(ns, "name") == "android.intent.category.LAUNCHER") {
                    launcher = a.getAttributeNS(ns, "name")
                }
            }
        }
        assertNotNull(launcher)
        assertEquals(HomeShortcut.TARGET_ACTIVITY, "com.pillreminder.android" + launcher)
    }
}
