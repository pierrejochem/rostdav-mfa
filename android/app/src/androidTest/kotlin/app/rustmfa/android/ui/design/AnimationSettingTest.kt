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
import java.util.concurrent.atomic.AtomicReference

class AnimationSettingTest {
    @get:Rule val rule = createComposeRule()

    private var originalScale = "1"

    private fun shell(command: String): String {
        val pfd = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
        return android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).use { String(it.readBytes()) }
    }

    private fun setScale(value: String) {
        shell("settings put global animator_duration_scale $value")
    }

    @After fun restore() = setScale(originalScale)

    @Test fun glassStyleFollowsTheAnimationSetting() {
        val read = shell("settings get global animator_duration_scale").trim()
        originalScale = if (read.toFloatOrNull() == null) "1" else read
        assumeTrue(Build.VERSION.SDK_INT >= 30)
        setScale("1")
        val style = AtomicReference(GlassStyle.Solid)
        rule.setContent {
            style.set(rememberGlassStyle())
            Text("probe")
        }
        rule.waitUntil(5_000) { style.get() == GlassStyle.Translucent }

        setScale("0")
        rule.waitUntil(5_000) { style.get() == GlassStyle.Solid }
        assertEquals(GlassStyle.Solid, style.get())

        setScale("1")
        rule.waitUntil(5_000) { style.get() == GlassStyle.Translucent }
        assertEquals(GlassStyle.Translucent, style.get())
    }
}
