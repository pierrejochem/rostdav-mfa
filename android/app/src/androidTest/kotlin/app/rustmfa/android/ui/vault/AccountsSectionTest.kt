package app.rustmfa.android.ui.vault

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import app.rustmfa.android.ui.RustMfaTheme
import app.rustmfa.android.vault.AccountRow
import app.rustmfa.android.vault.VaultUiState
import app.rustmfa.vault.OtpType
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test

class AccountsSectionTest {
    @get:Rule val rule = createComposeRule()

    /** Records every callback as "name:arg". */
    private val calls = mutableListOf<String>()

    private fun totp(id: String = "t1", issuer: String = "GitHub", label: String = "alice", urgent: Boolean = false) =
        AccountRow(id, issuer, label, OtpType.TOTP, "482 731", if (urgent) 4 else 22, 30, urgent)

    private fun hotp(id: String = "h1") = AccountRow(id, "Counter", "bob", OtpType.HOTP, null, 0, 30, false)

    private fun show(state: VaultUiState, showNudge: Boolean = false, width360: Boolean = false, fontScale: Float = 1f) {
        val base = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.density
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(base, fontScale)) {
                RustMfaTheme {
                    val m = if (width360) Modifier.width(360.dp) else Modifier
                    Column(m.verticalScroll(rememberScrollState())) {
                        AccountsSection(
                            state = state,
                            showNudge = showNudge,
                            onUnlock = { calls += "unlock" },
                            onLock = { calls += "lock" },
                            onAdd = { calls += "add" },
                            onCopy = { calls += "copy:$it" },
                            onGenerate = { calls += "generate:$it" },
                            onOpenMenu = { calls += "menu:$it" },
                            onEdit = { calls += "edit:$it" },
                            onDelete = { calls += "delete:$it" },
                            onBackup = { calls += "backup" },
                            onDismissNudge = { calls += "dismiss" },
                            onRestore = { calls += "restore" },
                            onNewVault = { calls += "new" },
                        )
                    }
                }
            }
        }
    }

    @Test fun noVaultInvitesTheFirstAccount() {
        show(VaultUiState.NoVault)
        rule.onNodeWithText("Authenticator vault").assertIsDisplayed()
        rule.onNodeWithText("Add your first account").performClick()
        assertEquals(listOf("add"), calls)
    }

    @Test fun lockedShowsAnUnlockButton() {
        show(VaultUiState.Locked)
        rule.onNodeWithText("Vault locked").assertIsDisplayed()
        rule.onNodeWithText("Unlock").performClick()
        assertEquals(listOf("unlock"), calls)
    }

    @Test fun emptyOffersAddAccount() {
        show(VaultUiState.Empty)
        rule.onNodeWithText("No accounts yet").assertIsDisplayed()
        rule.onNodeWithText("Add account").performClick()
        assertEquals(listOf("add"), calls)
    }

    @Test fun needsResetOffersRestoreAndANewVault() {
        show(VaultUiState.NeedsReset)
        rule.onNodeWithText("The vault cannot be opened").assertIsDisplayed()
        rule.onNodeWithText("Restore from a backup").performClick()
        rule.onNodeWithText("Start a new vault").performClick()
        assertEquals(listOf("restore", "new"), calls)
    }

    @Test fun loadingRendersNothing() {
        show(VaultUiState.Loading)
        rule.onAllNodes(hasText("", substring = true)).assertCountEquals(0)
    }

    @Test fun theHeaderLocksAndAdds() {
        show(VaultUiState.Unlocked(listOf(totp())))
        rule.onNodeWithText("Lock now").performClick()
        rule.onNodeWithContentDescription("Add account").performClick()
        assertEquals(listOf("lock", "add"), calls)
    }

    @Test fun noLockButtonWhileLocked() {
        show(VaultUiState.Locked)
        rule.onAllNodesWithText("Lock now").assertCountEquals(0)
    }

    @Test fun unlockedRowsShowIssuerLabelAndTheGroupedCode() {
        show(VaultUiState.Unlocked(listOf(totp(), totp("t2", "Mail", "bob"))))
        for (t in listOf("GitHub", "alice", "Mail", "bob")) rule.onNodeWithText(t, useUnmergedTree = true).assertIsDisplayed()
        rule.onAllNodesWithText("482 731", useUnmergedTree = true).assertCountEquals(2)
        val description = rule.onNodeWithTag("account-row-t1").fetchSemanticsNode().config[SemanticsProperties.ContentDescription]
        assertEquals(listOf("GitHub, alice, 22 seconds left"), description)
        assertFalse(description.any { "482" in it || "731" in it }, "the code digits are in the content description")
    }

    @Test fun aHotpRowSaysTapToGenerateAndHasNoRing() {
        show(VaultUiState.Unlocked(listOf(totp(), hotp())))
        rule.onNodeWithText("Tap to generate", useUnmergedTree = true).assertIsDisplayed()
        rule.onAllNodesWithTag("account-ring-h1", useUnmergedTree = true).assertCountEquals(0)
        rule.onAllNodesWithTag("account-ring-t1", useUnmergedTree = true).assertCountEquals(1)
    }

    @Test fun anUrgentRowIsMarked() {
        show(VaultUiState.Unlocked(listOf(totp("t1", urgent = true), totp("t2", "Mail", "bob"))))
        rule.onAllNodesWithTag("account-urgent-t1", useUnmergedTree = true).assertCountEquals(1)
        rule.onAllNodesWithTag("account-urgent-t2", useUnmergedTree = true).assertCountEquals(0)
    }

    @Test fun aTapCopiesATotpCodeAndGeneratesAHotpCode() {
        show(VaultUiState.Unlocked(listOf(totp(), hotp())))
        rule.onNodeWithTag("account-row-t1").performClick()
        rule.onNodeWithTag("account-row-h1").performClick()
        assertEquals(listOf("copy:t1", "generate:h1"), calls)
    }

    @Test fun aLongPressOpensTheMenu() {
        show(VaultUiState.Unlocked(listOf(totp())))
        rule.onNodeWithTag("account-row-t1").performTouchInput { longClick() }
        assertEquals(listOf("menu:t1"), calls)
    }

    @Test fun aRowOffersCopyEditAndDeleteAsCustomActions() {
        show(VaultUiState.Unlocked(listOf(totp())))
        val actions = rule.onNodeWithTag("account-row-t1").fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertEquals(listOf("Copy", "Edit", "Delete"), actions.map { it.label })
        rule.runOnIdle { actions.forEach { it.action() } }
        assertEquals(listOf("copy:t1", "edit:t1", "delete:t1"), calls)
    }

    @Test fun noSemanticsNodeOfARowHoldsTheCodeDigitsAndTheTapSaysCopy() {
        show(VaultUiState.Unlocked(listOf(totp(), hotp(), hotp("h2").copy(code = "1234 5678"))))
        // the merged tree is what TalkBack and other accessibility services read
        rule.onAllNodes(hasText("482", substring = true) or hasContentDescription("482", substring = true)).assertCountEquals(0)
        rule.onAllNodes(hasText("1234", substring = true) or hasContentDescription("1234", substring = true)).assertCountEquals(0)
        for (id in listOf("t1", "h1", "h2")) {
            val config = rule.onNodeWithTag("account-row-$id").fetchSemanticsNode().config
            val text = config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString { it.text }
            assertFalse(text.any { it.isDigit() }, "row $id exposes digits: $text")
        }
        assertEquals("Copy", rule.onNodeWithTag("account-row-t1").fetchSemanticsNode().config[SemanticsActions.OnClick].label)
        assertEquals("Copy", rule.onNodeWithTag("account-row-h2").fetchSemanticsNode().config[SemanticsActions.OnClick].label)
        // a HOTP row with no code yet: one label for the tap and its action
        val hotpRow = rule.onNodeWithTag("account-row-h1").fetchSemanticsNode().config
        assertEquals("Generate code", hotpRow[SemanticsActions.OnClick].label)
        assertEquals(listOf("Generate code", "Edit", "Delete"), hotpRow[SemanticsActions.CustomActions].map { it.label })
    }

    @Test fun aHotpRowWithACodeOffersTheNextCodeAsAnAction() {
        show(VaultUiState.Unlocked(listOf(hotp().copy(code = "903 214"))))
        val actions = rule.onNodeWithTag("account-row-h1").fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertEquals(listOf("Copy", "Next code", "Edit", "Delete"), actions.map { it.label })
        rule.runOnIdle { actions.first { it.label == "Next code" }.action() }
        assertEquals(listOf("generate:h1"), calls)
    }

    @Test fun theTalkBackEditAndDeleteActionsOpenTheirDialogs() {
        val state = VaultUiState.Unlocked(listOf(totp()))
        rule.setContent {
            RustMfaTheme {
                var menu by remember { mutableStateOf<String?>(null) }
                var editing by remember { mutableStateOf<String?>(null) }
                var deleting by remember { mutableStateOf<String?>(null) }
                AccountActions(state, menu, { menu = null }, editing, { editing = it }, deleting, { deleting = it }, {}, {}, { _, _, _ -> }, {})
                AccountsSection(
                    state, false, {}, {}, {}, {}, {}, onOpenMenu = { menu = it }, onEdit = { editing = it }, onDelete = { deleting = it },
                    onBackup = {}, onDismissNudge = {}, onRestore = {}, onNewVault = {},
                )
            }
        }
        val actions = rule.onNodeWithTag("account-row-t1").fetchSemanticsNode().config[SemanticsActions.CustomActions]
        rule.runOnIdle { actions.first { it.label == "Edit" }.action() }
        rule.onNodeWithText("Save").assertIsDisplayed()
        rule.onNodeWithText("Cancel").performClick()
        rule.onNodeWithText("Save").assertDoesNotExist()
        rule.runOnIdle { actions.first { it.label == "Delete" }.action() }
        rule.onNodeWithText("Delete GitHub?", substring = true).assertIsDisplayed()
        // straight to the dialogs: the sheet never opened
        rule.onAllNodesWithText("Copy").assertCountEquals(0)
    }

    @Test fun theGenerateActionOnAHotpRowWithNoCodeGenerates() {
        show(VaultUiState.Unlocked(listOf(hotp())))
        val actions = rule.onNodeWithTag("account-row-h1").fetchSemanticsNode().config[SemanticsActions.CustomActions]
        rule.runOnIdle { actions.first { it.label == "Generate code" }.action() }
        assertEquals(listOf("generate:h1"), calls)
    }

    @Test fun theNudgeShowsOnlyWhenAsked() {
        show(VaultUiState.Unlocked(listOf(totp())), showNudge = true)
        rule.onNodeWithText("No backup yet").assertIsDisplayed()
        rule.onNodeWithText("Make a backup").performClick()
        rule.onNodeWithText("Later").performClick()
        assertEquals(listOf("backup", "dismiss"), calls)
    }

    @Test fun noNudgeWhenNotAsked() {
        show(VaultUiState.Unlocked(listOf(totp())), showNudge = false)
        rule.onAllNodesWithText("No backup yet").assertCountEquals(0)
    }

    @Test fun unlockStaysReachableAt360DpAndTwiceTheFontSize() {
        show(VaultUiState.Locked, width360 = true, fontScale = 2f)
        rule.onNodeWithText("Unlock").performScrollTo().assertIsDisplayed()
    }

    @Test fun anEightDigitCodeShowsWholeAt360DpAndTwiceTheFontSize() {
        show(VaultUiState.Unlocked(listOf(totp().copy(code = "4827 3105"))), width360 = true, fontScale = 2f)
        val code = rule.onNodeWithText("4827 3105", useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode()
        val results = mutableListOf<TextLayoutResult>()
        code.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
        val layout = results.first()
        assertEquals(1, layout.lineCount)
        assertFalse(layout.hasVisualOverflow, "the code is clipped")
        val row = rule.onNodeWithTag("account-row-t1").fetchSemanticsNode().boundsInRoot
        assertTrue(code.boundsInRoot.right <= row.right, "the code runs past the row: ${code.boundsInRoot} in $row")
        assertTrue(code.boundsInRoot.width >= layout.size.width, "the code is narrower than its text")
        // it did not fit beside the names, so it sits under them
        val title = rule.onNodeWithText("GitHub", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue(code.boundsInRoot.top >= title.bottom, "the code is not under the names: ${code.boundsInRoot}, names $title")
    }

    @Test fun aSixDigitCodeStaysBesideTheNamesAt360DpAndNormalFontSize() {
        show(VaultUiState.Unlocked(listOf(totp())), width360 = true, fontScale = 1f)
        val code = rule.onNodeWithText("482 731", useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val title = rule.onNodeWithText("GitHub", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue(code.left >= title.right, "the code is not right of the names: $code, names $title")
        assertTrue(code.top < title.bottom, "the code moved under the names: $code, names $title")
    }

    @Test fun aLongIssuerIsCutAndTheCodeStaysAt360DpAndTwiceTheFontSize() {
        val long = "A very long service name that cannot possibly fit on one line"
        show(VaultUiState.Unlocked(listOf(totp(issuer = long))), width360 = true, fontScale = 2f)
        val results = mutableListOf<TextLayoutResult>()
        rule.onNodeWithText(long, useUnmergedTree = true).fetchSemanticsNode().config
            .getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
        val layout = results.first()
        assertEquals(1, layout.lineCount)
        assertTrue(layout.isLineEllipsized(0), "the long issuer is not ellipsised")
        rule.onNodeWithText("482 731", useUnmergedTree = true).assertIsDisplayed()
    }
}
