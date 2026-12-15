package com.pillreminder.android

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.pillreminder.android.ui.theme.DarkColors
import com.pillreminder.android.ui.theme.DarkPillColors
import com.pillreminder.android.ui.theme.Dimens
import com.pillreminder.android.ui.theme.LightColors
import com.pillreminder.android.ui.theme.LightPillColors
import com.pillreminder.android.ui.theme.PillColors
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale

/** `ui/theme/Theme.kt` must match `shared/design/tokens.json` (plan §2.0, §1.7). */
class ThemeTokensTest {
    private val tokens: JSONObject by lazy { JSONObject(RepoFiles.find("shared/design/tokens.json").readText()) }

    private fun hex(c: Color): String = String.format(Locale.US, "#%06X", c.toArgb() and 0xFFFFFF)

    private fun semantic(p: PillColors, name: String): Color = when (name) {
        "success" -> p.success
        "successFill" -> p.successFill
        "danger" -> p.danger
        "warning" -> p.warning
        "warningText" -> p.warningText
        "muted" -> p.muted
        "activeCardBg" -> p.activeCardBg
        else -> error("no semantic token $name")
    }

    @Test
    fun semanticColoursMatchTokens() {
        val names = listOf("success", "successFill", "danger", "warning", "warningText", "muted", "activeCardBg")
        val colors = tokens.getJSONObject("colors")
        for (n in names) {
            val t = colors.getJSONObject(n)
            assertEquals("$n light", t.getString("light"), hex(semantic(LightPillColors, n)))
            assertEquals("$n dark", t.getString("dark"), hex(semantic(DarkPillColors, n)))
        }
    }

    @Test
    fun materialRolesMatchTokens() {
        val colors = tokens.getJSONObject("colors")
        assertEquals(colors.getJSONObject("primary").getString("light"), hex(LightColors.primary))
        assertEquals(colors.getJSONObject("primary").getString("dark"), hex(DarkColors.primary))
        assertEquals(colors.getJSONObject("outline").getString("light"), hex(LightColors.outline))
        assertEquals(colors.getJSONObject("outline").getString("dark"), hex(DarkColors.outline))
        // surface / onSurface are the M3 baseline values.
        for (role in listOf("surface", "onSurface")) {
            assertEquals("m3-baseline", colors.getJSONObject(role).getString("light"))
            assertEquals("m3-baseline", colors.getJSONObject(role).getString("dark"))
        }
        assertEquals(lightColorScheme().surface, LightColors.surface)
        assertEquals(lightColorScheme().onSurface, LightColors.onSurface)
        assertEquals(darkColorScheme().surface, DarkColors.surface)
        assertEquals(darkColorScheme().onSurface, DarkColors.onSurface)
    }

    @Test
    fun sizesMatchTokens() {
        val s = tokens.getJSONObject("sizes")
        assertEquals(s.getInt("min_touch_dp").toFloat(), Dimens.minTouch.value)
        assertEquals(s.getInt("primary_ack_dp").toFloat(), Dimens.primaryAck.value)
        assertEquals(s.getInt("screen_padding_dp").toFloat(), Dimens.screenPadding.value)
        assertEquals(s.getInt("card_gap_dp").toFloat(), Dimens.cardGap.value)
        assertEquals(s.getInt("inner_gap_dp").toFloat(), Dimens.innerGap.value)
        assertEquals(s.getInt("dose_label_sp").toFloat(), Dimens.doseLabel.value)
        assertEquals(s.getInt("primary_ack_sp").toFloat(), Dimens.primaryAckText.value)
        assertTrue(Dimens.minTouch.value >= 56f)
    }
}

/** Finds a repo-level file from the Gradle test working directory (the module dir). */
object RepoFiles {
    fun find(relative: String): File {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            val f = File(dir, relative)
            if (f.isFile) return f
            dir = dir.parentFile
        }
        error("$relative not found above ${File("").absolutePath}")
    }
}
