package app.rustmfa.android.ui.design

import android.os.Build
import androidx.compose.material3.Text
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.assertEquals

class AnimationSettingTest {
    @get:Rule val rule = createComposeRule()

    private fun setScale(value: Int) {
        val pfd = InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand("settings put global animator_duration_scale $value")
        android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes() }
    }

    @After fun restore() = setScale(1)

    @Test fun glassStyleFollowsTheAnimationSetting() {
        assumeTrue(Build.VERSION.SDK_INT >= 30)
        setScale(1)
        var style = GlassStyle.Solid
        rule.setContent {
            style = rememberGlassStyle()
            Text("probe")
        }
        rule.waitUntil(5_000) { style == GlassStyle.Translucent }

        setScale(0)
        rule.waitUntil(5_000) { style == GlassStyle.Solid }
        assertEquals(GlassStyle.Solid, style)

        setScale(1)
        rule.waitUntil(5_000) { style == GlassStyle.Translucent }
        assertEquals(GlassStyle.Translucent, style)
    }
}
