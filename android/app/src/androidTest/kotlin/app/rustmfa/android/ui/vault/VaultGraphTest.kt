package app.rustmfa.android.ui.vault

import android.Manifest
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.compose.DialogNavigator
import androidx.navigation.testing.TestNavHostController
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import app.rustmfa.android.AppContainer
import app.rustmfa.android.ui.AppNavigation
import app.rustmfa.android.ui.Dest
import app.rustmfa.android.ui.OnboardingScreen
import app.rustmfa.android.ui.OnboardingViewModel
import app.rustmfa.android.ui.RustMfaTheme
import app.rustmfa.android.vault.BackupViewModel
import app.rustmfa.android.vault.VaultViewModel
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * The real [AppNavigation] and [vaultGraph] on a [TestNavHostController]: where the add flow goes back to, and which
 * destinations hold FLAG_SECURE. The onboarding screens that show the enrollment token are checked here as well.
 */
class VaultGraphTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    // the onboarding scanner asks for the camera otherwise, and the system dialog covers the activity
    @get:Rule val camera: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA)

    private val app = AppContainer.get(InstrumentationRegistry.getInstrumentation().targetContext)
    private lateinit var nav: TestNavHostController

    /** The pickers the screens asked for; none is opened, so the activity stays in front. */
    private val launched = mutableListOf<String>()
    private val pickers = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                launched += contract.javaClass.simpleName
            }
        }
    }

    private fun secure() = rule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0

    /** The app's navigation on Home, with the real vault graph; [homeSecure] is what MainActivity passes for an open vault. */
    private fun showApp(homeSecure: Boolean = false) {
        rule.setContent {
            val ctx = LocalContext.current
            nav = remember {
                TestNavHostController(ctx).apply {
                    navigatorProvider.addNavigator(ComposeNavigator())
                    navigatorProvider.addNavigator(DialogNavigator())
                }
            }
            val vm: VaultViewModel = viewModel(factory = viewModelFactory {
                initializer { VaultViewModel(app.vault, System::currentTimeMillis, app.clipboard, app.vaultPrefs, app.backupFiles, app.appScope) }
            })
            val backupFactory = remember {
                viewModelFactory { initializer { BackupViewModel(app.vault, app.backupFiles, app.vaultPrefs, System::currentTimeMillis) } }
            }
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides pickers) {
                RustMfaTheme {
                    AppNavigation(
                        enrolled = true,
                        server = "rd.example",
                        version = "test",
                        homeSecure = homeSecure,
                        home = { _, _ -> Text("Home content") },
                        requests = {},
                        onboarding = {},
                        approve = { _, _ -> },
                        nav = nav,
                        vaultGraph = { n -> vaultGraph(n, vm, backupFactory) },
                    )
                }
            }
        }
        rule.waitForIdle()
    }

    private fun onUi(block: () -> Unit) {
        rule.runOnUiThread(block)
        rule.waitForIdle()
    }

    @Test
    fun addThenImportThenBackLandsOnTheOverview() {
        showApp()
        onUi { nav.navigate(VaultDest.ADD) }
        rule.onNodeWithText("Import a backup").performClick()
        rule.waitForIdle()
        assertEquals(Dest.BACKUP, nav.currentDestination?.route)
        assertEquals(listOf("OpenDocument"), launched, "Import opens the restore picker")
        onUi { rule.activity.onBackPressedDispatcher.onBackPressed() }
        assertEquals(Dest.HOME, nav.currentDestination?.route, "Back from the restore must skip the Add screen")
        rule.onNodeWithText("Home content").assertExists()
    }

    @Test
    fun settingsDoesNotHoldTheFlagWhileTheVaultIsOpen() {
        showApp(homeSecure = true)
        assertTrue(secure(), "Home must hold FLAG_SECURE while the vault is open")
        onUi { nav.navigate(Dest.SETTINGS) }
        assertFalse(secure(), "Settings shows no secret: screenshots must work there")
        onUi { nav.popBackStack() }
        assertTrue(secure(), "back on Home the flag must return")
    }

    @Test
    fun theOnboardingScanAndManualTokenScreensHoldTheFlag() {
        val vm = OnboardingViewModel(app.enrollmentRepository(), allowHttp = true)
        rule.setContent { RustMfaTheme { OnboardingScreen(vm, defaultName = "Phone", onDone = {}) } }
        rule.waitForIdle()
        assertFalse(secure(), "the start screen shows no secret")
        onUi { vm.startScan() }
        assertTrue(secure(), "the scanner shows the enrollment QR code")
        onUi { vm.reset() }
        assertFalse(secure(), "the flag must go when the scanner leaves")
        rule.onNodeWithText("Enter by hand").performClick()
        rule.waitForIdle()
        assertTrue(secure(), "the manual form shows the typed enrollment token")
        rule.onNodeWithText("Back").performClick()
        rule.waitForIdle()
        assertFalse(secure(), "the flag must go when the manual form leaves")
    }
}
