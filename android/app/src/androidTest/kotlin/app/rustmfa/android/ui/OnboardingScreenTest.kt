package app.rustmfa.android.ui

import android.Manifest
import android.content.pm.PackageManager
import android.content.res.Configuration
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import android.os.ParcelFileDescriptor
import android.content.ContextWrapper
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class OnboardingScreenTest {
    @get:Rule val rule = createComposeRule()

    @Test
    fun manualFormNeedsBothFieldsBeforeTheButtonWorks() {
        rule.setContent { RustMfaTheme { ManualEnrollScreen(onContinue = { _, _ -> }, onBack = {}) } }
        rule.onNodeWithText("Server address").assertExists()
        rule.onNodeWithText("Enrollment token").assertExists()
        rule.onNodeWithText("Continue").assertIsNotEnabled()
        rule.onNodeWithText("Server address").performTextInput("https://rd.example")
        rule.onNodeWithText("Continue").assertIsNotEnabled()
        rule.onNodeWithText("Enrollment token").performTextInput("T".repeat(40))
        rule.onNodeWithText("Continue").assertIsEnabled()
    }

    /**
     * The real system dialog. It only appears while the app does not hold CAMERA. VaultGraphTest and
     * AddFlowSecureTest grant it for the rest of the install, and the grant cannot be taken back
     * here: revoking a runtime permission kills the app's process, which is this test's process.
     * A full run starts this class before those two, so the test runs there; a run that puts them
     * first skips it, and [aDeniedCameraKeepsManualEntryUsable] still covers the denial.
     */
    @Test
    fun scanningAsksForTheCameraAndADenialKeepsManualEntryUsable() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        assumeTrue(
            "camera permission already granted on this install",
            ctx.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED,
        )
        // an earlier denial on a kept install sets "don't ask again"; flags change without a kill
        shell("pm clear-permission-flags ${ctx.packageName} ${Manifest.permission.CAMERA} user-set user-fixed")
        rule.setContent { RustMfaTheme { ScanScreen(onText = {}, onManual = {}, onBack = {}) } }
        val device = UiDevice.getInstance(inst)
        val deny = By.res("com.android.permissioncontroller:id/permission_deny_button")
        assertTrue(device.wait(Until.hasObject(deny), 20_000), "the system camera permission dialog did not appear")
        // a tap while the dialog is still animating in can be lost (seen on fresh installs):
        // tap again until the dialog is gone; a tap that worked closes it, so it never denies twice
        device.waitForIdle()
        var closed = false
        for (attempt in 1..3) {
            device.findObject(deny)?.click()
            closed = device.wait(Until.gone(deny), 5_000)
            if (closed) break
        }
        assertTrue(closed, "the deny button did not close the system dialog")
        // The compose test clock only moves when the test syncs with the rule, so a bare
        // UiAutomator wait would never see the banner: waitUntil moves the clock, and UiAutomator
        // looks at the screen, which needs no compose hierarchy while the dialog closes.
        rule.waitUntil(20_000) { device.hasObject(By.text(DENIED)) }
        assertTrue(device.wait(Until.hasObject(By.text("Enter by hand")), 20_000), "the manual entry button is missing")
    }

    /**
     * The same denial without the system dialog, so it runs whatever the install holds: the screen
     * sees a context without CAMERA, and the permission request is answered "denied" in-process.
     */
    @Test
    fun aDeniedCameraKeepsManualEntryUsable() {
        val asked = mutableListOf<Any?>()
        var manual = 0
        rule.setContent {
            val base = LocalContext.current
            val noCamera = object : ContextWrapper(base) {
                override fun checkPermission(permission: String, pid: Int, uid: Int): Int =
                    if (permission == Manifest.permission.CAMERA) PackageManager.PERMISSION_DENIED else super.checkPermission(permission, pid, uid)
            }
            val denyAll = object : ActivityResultRegistryOwner {
                override val activityResultRegistry = object : ActivityResultRegistry() {
                    override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                        asked += input
                        dispatchResult(requestCode, false)
                    }
                }
            }
            CompositionLocalProvider(LocalContext provides noCamera, LocalActivityResultRegistryOwner provides denyAll) {
                RustMfaTheme { ScanScreen(onText = {}, onManual = { manual++ }, onBack = {}) }
            }
        }
        rule.waitForIdle()
        assertEquals(listOf<Any?>(Manifest.permission.CAMERA), asked, "the screen must ask for the camera once")
        rule.onNodeWithText(DENIED).assertIsDisplayed()
        rule.onNodeWithText("Enter by hand").performClick()
        assertEquals(1, manual)
    }

    @Test
    fun startScreenShowsTheWordmarkAndTallButtons() {
        rule.setContent { RustMfaTheme { OnboardingStart(onScan = {}, onManual = {}) } }
        rule.onNodeWithContentDescription("rostdav-mfa").assertIsDisplayed()
        rule.onNodeWithText("Scan QR code").assertHeightIsAtLeast(56.dp)
        rule.onNodeWithText("Enter by hand").assertHeightIsAtLeast(56.dp)
    }

    @Test
    fun germanLabelsAreNotClippedAtTheDefaultFontScale() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val conf = Configuration(base.resources.configuration).apply { setLocale(Locale.GERMAN) }
        val de = base.createConfigurationContext(conf)
        rule.setContent {
            CompositionLocalProvider(LocalContext provides de, LocalConfiguration provides conf) {
                RustMfaTheme { OnboardingStart(onScan = {}, onManual = {}) }
            }
        }
        for (label in listOf(de.getString(app.rustmfa.android.R.string.scan_button), de.getString(app.rustmfa.android.R.string.manual_button))) {
            rule.onNodeWithText(label).assertIsDisplayed()
            val layout = textLayout(rule.onNodeWithText(label).fetchSemanticsNode().config)
            assertEquals(1, layout.lineCount, "'$label' wraps")
            assertTrue(layout.multiParagraph.maxIntrinsicWidth <= layout.size.width, "'$label' is clipped: ${layout.multiParagraph.maxIntrinsicWidth} > ${layout.size.width}")
            assertFalse(layout.didOverflowHeight, "'$label' overflows its height")
        }
    }

    @Test
    fun theFailureScreenScrollsToItsButtonAtTwiceTheFontSize() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.density
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides androidx.compose.ui.unit.Density(base, fontScale = 2f)) {
                RustMfaTheme { OnboardingFailed("The server could not be reached. ".repeat(6), onRetry = {}) }
            }
        }
        rule.onNodeWithText("Try again").performScrollTo().assertIsDisplayed()
    }

    private fun shell(cmd: String) {
        val pfd = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(cmd)
        // read to the end: the command has finished when its output closes
        ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes() }
    }

    private companion object {
        const val DENIED = "Camera access was denied. You can still enter the address and token by hand."
    }

    private fun textLayout(config: androidx.compose.ui.semantics.SemanticsConfiguration): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
        return results.first()
    }
}
