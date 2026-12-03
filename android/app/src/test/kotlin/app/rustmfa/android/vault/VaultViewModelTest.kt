package app.rustmfa.android.vault

import android.net.Uri
import app.rustmfa.android.R
import app.rustmfa.android.ui.design.groupCode
import app.rustmfa.vault.Otp
import app.rustmfa.vault.OtpAccount
import app.rustmfa.vault.OtpType
import app.rustmfa.vault.VaultAuthRequiredException
import app.rustmfa.vault.VaultCorruptException
import app.rustmfa.vault.VaultKeyLostException
import app.rustmfa.vault.VaultLockedException
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.CoroutineScope
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain

@OptIn(ExperimentalCoroutinesApi::class)
class VaultViewModelTest {
    private val main = UnconfinedTestDispatcher()

    /** Wall-clock offset added to virtual time, in milliseconds. */
    private var offset = 0L
    private val clock = { offset + main.scheduler.currentTime }
    private val gateway = FakeVaultGateway(clock)
    private val clipboard = FakeClipboard()
    private val prefs = FakePrefs()

    private val rfcSecret = "12345678901234567890".toByteArray(Charsets.US_ASCII)
    private val totp = OtpAccount("", OtpType.TOTP, "Example", "alice", rfcSecret)
    private val hotp = OtpAccount("", OtpType.HOTP, "Counter", "bob", rfcSecret)

    @BeforeTest fun setUp() = Dispatchers.setMain(main)

    /** Stands in for the app-wide scope of AppContainer: it outlives the view model. */
    private val appScope = CoroutineScope(SupervisorJob() + main)

    @AfterTest fun tearDown() {
        appScope.cancel()
        Dispatchers.resetMain()
    }

    /** How many values the ticker produced: it only runs while it is collected. */
    private var ticks = 0

    private class FakeClipboard : ClipboardWriter {
        val copied = mutableListOf<String>()
        val cleared = mutableListOf<String>()

        override fun copySensitive(text: String) {
            copied += text
        }

        override fun clearIfStillOurs(text: String) {
            cleared += text
        }
    }

    private class FakePrefs : VaultPrefs {
        override var lastBackupAt: Long? = null
        override var nudgeHiddenUntil: Long = 0
    }

    private object NoFiles : BackupFiles {
        override suspend fun read(uri: Uri, maxBytes: Int): ByteArray = error("unused")

        override suspend fun write(uri: Uri, bytes: ByteArray) = error("unused")

        override suspend fun isEmpty(uri: Uri): Boolean = error("unused")

        override suspend fun delete(uri: Uri) = error("unused")
    }

    /** Ends the view model's ticker when a test is over, so runTest does not chase it through virtual time. */
    private var finished = false

    private fun viewModel(files: BackupFiles = NoFiles, restore: RestoreFlow = RestoreFlow(gateway, cpu = main)) =
        VaultViewModel(
            gateway, clock, clipboard, prefs, files, appScope,
            ticker = secondTicker(clock).takeWhile { !finished }.onEach { ticks++ },
            restore = restore,
        )

    private fun vaultTest(body: suspend TestScope.() -> Unit) = runTest(main) {
        try {
            body()
        } finally {
            finished = true
        }
    }

    private fun TestScope.events(vm: VaultViewModel): List<VaultEvent> {
        val out = mutableListOf<VaultEvent>()
        backgroundScope.launch(main) { vm.events.toList(out) }
        return out
    }

    /** A stored, unlocked vault holding [accounts]. */
    private suspend fun openVault(vararg accounts: OtpAccount) {
        gateway.stored = emptyList()
        gateway.session.open()
        if (accounts.isNotEmpty()) gateway.session.import(accounts.toList())
    }

    private fun VaultViewModel.rows() = assertIs<VaultUiState.Unlocked>(state.value).rows

    @Test
    fun `no vault, then unlock gives Empty`() = vaultTest {
        val vm = viewModel()
        assertEquals(VaultUiState.NoVault, vm.state.value)
        vm.unlock()
        assertEquals(VaultUiState.Empty, vm.state.value)
    }

    @Test
    fun `a stored vault starts Locked and unlocks to its rows`() = vaultTest {
        gateway.stored = emptyList()
        gateway.session.open()
        gateway.session.import(listOf(totp))
        gateway.session.lock()
        val vm = viewModel()
        assertEquals(VaultUiState.Locked, vm.state.value)
        vm.unlock()
        assertEquals(1, vm.rows().size)
    }

    @Test
    fun `a cancelled prompt stays Locked and emits nothing`() = vaultTest {
        gateway.stored = emptyList()
        val vm = viewModel()
        val events = events(vm)
        gateway.unlockFailures += VaultAuthRequiredException()
        vm.unlock()
        assertEquals(VaultUiState.Locked, vm.state.value)
        assertTrue(events.isEmpty())
    }

    @Test
    fun `a lost key or a corrupt vault needs a reset`() = vaultTest {
        gateway.stored = emptyList()
        val vm = viewModel()
        val events = events(vm)
        gateway.unlockFailures += VaultKeyLostException()
        vm.unlock()
        assertEquals(VaultUiState.NeedsReset, vm.state.value)
        assertTrue(events.isEmpty())
        val vm2 = viewModel()
        val events2 = events(vm2)
        gateway.unlockFailures += VaultCorruptException()
        vm2.unlock()
        assertEquals(VaultUiState.NeedsReset, vm2.state.value)
        assertTrue(events2.isEmpty())
    }

    @Test
    fun `a failing hasVault ends in Locked, not Loading`() = vaultTest {
        gateway.stored = emptyList()
        gateway.hasVaultFailure = IOException("cannot read")
        val vm = viewModel()
        assertEquals(VaultUiState.Locked, vm.state.value)
    }

    @Test
    fun `a failing vault check keeps NeedsReset`() = vaultTest {
        val vm = brokenVault()
        gateway.hasVaultFailure = IOException("cannot read")
        vm.refresh()
        assertEquals(VaultUiState.NeedsReset, vm.state.value)
    }

    @Test
    fun `a failing vault check while open stays open`() = vaultTest {
        openVault(totp)
        val vm = viewModel()
        gateway.hasVaultFailure = IOException("cannot read")
        vm.refresh()
        assertEquals(1, vm.rows().size)
    }

    @Test
    fun `a cancelled vault check propagates`() = vaultTest {
        gateway.stored = emptyList()
        gateway.hasVaultFailure = CancellationException()
        val vm = viewModel()
        val events = events(vm)
        vm.refresh()
        assertEquals(VaultUiState.Loading, vm.state.value)
        assertTrue(events.isEmpty())
    }

    @Test
    fun `an unlock that finishes while hasVault is pending ends Unlocked`() = vaultTest {
        gateway.stored = emptyList()
        val gate = CompletableDeferred<Unit>()
        gateway.hasVaultGate = gate
        try {
            val vm = viewModel()
            assertEquals(VaultUiState.Loading, vm.state.value)
            vm.unlock()
            assertEquals(VaultUiState.Empty, vm.state.value)
            gate.complete(Unit)
            runCurrent()
            assertEquals(VaultUiState.Empty, vm.state.value)
        } finally {
            gate.complete(Unit)
        }
    }

    @Test
    fun `returning after 59 999 ms stays Unlocked`() = vaultTest {
        openVault(totp)
        val vm = viewModel()
        vm.appLeft()
        advanceTimeBy(59_999)
        runCurrent()
        vm.appReturned()
        assertIs<VaultUiState.Unlocked>(vm.state.value)
    }

    @Test
    fun `returning after 60 000 ms shows Locked`() = vaultTest {
        openVault(totp)
        val vm = viewModel()
        vm.appLeft()
        advanceTimeBy(60_000)
        runCurrent()
        vm.appReturned()
        assertEquals(VaultUiState.Locked, vm.state.value)
    }

    @Test
    fun `the ticker updates the rows each second and the code changes at the boundary`() = vaultTest {
        offset = 28_000
        openVault(totp)
        val vm = viewModel()
        val first = vm.rows().single()
        assertEquals(2, first.secondsLeft)
        assertEquals(groupCode(Otp.totp(totp, 28)), first.code)
        advanceTimeBy(1_000)
        runCurrent()
        val second = vm.rows().single()
        assertEquals(1, second.secondsLeft)
        assertEquals(first.code, second.code)
        advanceTimeBy(1_000)
        runCurrent()
        val third = vm.rows().single()
        assertEquals(30, third.secondsLeft)
        assertEquals(groupCode(Otp.totp(totp, 30)), third.code)
        assertNotEquals(first.code, third.code)
    }

    @Test
    fun `the next tick shows Locked when the gateway locked itself`() = vaultTest {
        openVault(totp)
        val vm = viewModel()
        gateway.session.lock()
        assertIs<VaultUiState.Unlocked>(vm.state.value)
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(VaultUiState.Locked, vm.state.value)
    }

    @Test
    fun `copy puts the ungrouped code on the clipboard and clears it after 30 s`() = vaultTest {
        offset = 59_000
        openVault(totp)
        val vm = viewModel()
        val events = events(vm)
        val id = vm.rows().single().id
        vm.copy(id)
        assertEquals(listOf(Otp.totp(totp, 59)), clipboard.copied)
        assertEquals(listOf<VaultEvent>(VaultEvent.Copied), events)
        advanceTimeBy(29_999)
        runCurrent()
        assertTrue(clipboard.cleared.isEmpty())
        advanceTimeBy(1)
        runCurrent()
        assertEquals(clipboard.copied, clipboard.cleared)
    }

    @Test
    fun `adding a new account emits Added, an existing one Duplicate`() = vaultTest {
        openVault()
        val vm = viewModel()
        val events = events(vm)
        // each add gets its own copy: the view model zeroes the secret it was handed
        vm.addAccount(totp.copy(secret = rfcSecret.copyOf()))
        vm.addAccount(totp.copy(secret = rfcSecret.copyOf()))
        assertEquals(listOf(VaultEvent.Added, VaultEvent.Duplicate), events)
        assertEquals(1, vm.rows().size)
    }

    @Test
    fun `the first add on no vault unlocks and creates it`() = vaultTest {
        val vm = viewModel()
        val events = events(vm)
        vm.addAccount(totp)
        assertEquals(listOf("import", "unlock", "import"), gateway.calls)
        assertEquals(listOf<VaultEvent>(VaultEvent.Added), events)
        assertEquals(1, vm.rows().size)
    }

    @Test
    fun `add after a lock unlocks and retries once`() = vaultTest {
        openVault()
        val vm = viewModel()
        val events = events(vm)
        gateway.mutationFailures += VaultLockedException()
        vm.addAccount(totp)
        assertEquals(listOf("import", "unlock", "import"), gateway.calls)
        assertEquals(listOf<VaultEvent>(VaultEvent.Added), events)
    }

    @Test
    fun `add retries exactly once`() = vaultTest {
        openVault()
        val vm = viewModel()
        val events = events(vm)
        gateway.mutationFailures += VaultLockedException()
        gateway.mutationFailures += VaultAuthRequiredException()
        vm.addAccount(totp)
        assertEquals(listOf("import", "unlock", "import"), gateway.calls)
        assertEquals(listOf<VaultEvent>(VaultEvent.UnlockToSave), events)
        assertEquals(emptyList(), gateway.stored)
    }

    @Test
    fun `add with a cancelled prompt emits UnlockToSave and imports nothing`() = vaultTest {
        openVault()
        gateway.session.lock()
        val vm = viewModel()
        val events = events(vm)
        gateway.unlockFailures += VaultAuthRequiredException()
        vm.addAccount(totp)
        assertEquals(listOf<VaultEvent>(VaultEvent.UnlockToSave), events)
        assertEquals(emptyList(), gateway.stored)
        assertEquals(VaultUiState.Locked, vm.state.value)
    }

    @Test
    fun `a lockout during unlock shows the lockout message and not UnlockToSave`() = vaultTest {
        openVault()
        gateway.session.lock()
        val vm = viewModel()
        val events = events(vm)
        gateway.unlockFailures += VaultAuthRequiredException(lockedOut = true)
        vm.addAccount(totp)
        assertEquals(listOf<VaultEvent>(VaultEvent.Failed(R.string.vault_locked_out)), events)
        assertEquals(emptyList(), gateway.stored)
        assertEquals(VaultUiState.Locked, vm.state.value)
    }

    @Test
    fun `a lockout during a plain unlock shows the lockout message`() = vaultTest {
        openVault()
        gateway.session.lock()
        val vm = viewModel()
        val events = events(vm)
        gateway.unlockFailures += VaultAuthRequiredException(lockedOut = true, afterPrompt = true)
        vm.unlock()
        assertEquals(listOf<VaultEvent>(VaultEvent.Failed(R.string.vault_locked_out)), events)
        assertEquals(VaultUiState.Locked, vm.state.value)
    }

    @Test
    fun `an auth failure after a confirmed prompt shows its message`() = vaultTest {
        openVault()
        gateway.session.lock()
        val vm = viewModel()
        val events = events(vm)
        gateway.unlockFailures += VaultAuthRequiredException(afterPrompt = true)
        vm.addAccount(totp)
        assertEquals(listOf<VaultEvent>(VaultEvent.Failed(R.string.vault_unlock_failed_after_prompt)), events)
        assertEquals(emptyList(), gateway.stored)
        assertEquals(VaultUiState.Locked, vm.state.value)
    }

    @Test
    fun `a lock racing the unlock counts as a cancel`() = vaultTest {
        openVault()
        gateway.session.lock()
        val vm = viewModel()
        val events = events(vm)
        gateway.unlockFailures += VaultLockedException()
        vm.addAccount(totp)
        assertEquals(listOf<VaultEvent>(VaultEvent.UnlockToSave), events)
        assertEquals(emptyList(), gateway.stored)
        assertEquals(VaultUiState.Locked, vm.state.value)

        val vm2 = viewModel()
        val events2 = events(vm2)
        gateway.unlockFailures += VaultLockedException()
        vm2.unlock()
        assertTrue(events2.isEmpty())
        assertEquals(VaultUiState.Locked, vm2.state.value)
    }

    @Test
    fun `a lost key while adding moves to NeedsReset and says so`() = vaultTest {
        openVault()
        gateway.session.lock()
        val vm = viewModel()
        val events = events(vm)
        gateway.unlockFailures += VaultKeyLostException()
        vm.addAccount(totp)
        assertEquals(VaultUiState.NeedsReset, vm.state.value)
        assertEquals(listOf<VaultEvent>(VaultEvent.Failed(R.string.vault_needs_reset_toast)), events)
        assertEquals(emptyList(), gateway.stored)
    }

    @Test
    fun `a corrupt vault while adding moves to NeedsReset and says so`() = vaultTest {
        openVault()
        gateway.session.lock()
        val vm = viewModel()
        val events = events(vm)
        gateway.unlockFailures += VaultCorruptException()
        vm.addAccount(totp)
        assertEquals(VaultUiState.NeedsReset, vm.state.value)
        assertEquals(listOf<VaultEvent>(VaultEvent.Failed(R.string.vault_needs_reset_toast)), events)
        assertEquals(emptyList(), gateway.stored)
    }

    @Test
    fun `adding zeroes the caller's secret`() = vaultTest {
        openVault()
        val vm = viewModel()
        val added = totp.copy(secret = rfcSecret.copyOf())
        vm.addAccount(added)
        assertEquals(1, vm.rows().size)
        assertTrue(added.secret.all { it == 0.toByte() }, "the secret of an added account was not zeroed")
        assertTrue(gateway.stored.orEmpty().single().secret.contentEquals(rfcSecret))

        gateway.session.lock()
        gateway.unlockFailures += VaultAuthRequiredException()
        val cancelled = hotp.copy(secret = rfcSecret.copyOf())
        vm.addAccount(cancelled)
        assertEquals(1, gateway.stored.orEmpty().size)
        assertTrue(cancelled.secret.all { it == 0.toByte() }, "the secret of a cancelled add was not zeroed")
    }

    @Test
    fun `edit trims issuer and name`() = vaultTest {
        openVault(totp)
        val vm = viewModel()
        vm.updateAccount(vm.rows().single().id, "  Acme ", " bob ")
        val after = gateway.session.accounts().single()
        assertEquals("Acme" to "bob", after.issuer to after.label)
    }

    @Test
    fun `a second copy replaces the first clear job`() = vaultTest {
        offset = 59_000
        openVault(totp)
        val vm = viewModel()
        val id = vm.rows().single().id
        vm.copy(id)
        advanceTimeBy(20_000)
        runCurrent()
        vm.copy(id)
        assertEquals(2, clipboard.copied.size)
        assertNotEquals(clipboard.copied[0], clipboard.copied[1])
        advanceTimeBy(15_000)
        runCurrent()
        assertTrue(clipboard.cleared.isEmpty(), "the first copy's clear ran after a second copy")
        advanceTimeBy(15_000)
        runCurrent()
        assertEquals(listOf(clipboard.copied[1]), clipboard.cleared)
    }

    @Test
    fun `edit follows the retry rule`() = vaultTest {
        openVault(totp)
        val vm = viewModel()
        val events = events(vm)
        val id = vm.rows().single().id
        gateway.mutationFailures += VaultLockedException()
        vm.updateAccount(id, "New", "carol")
        assertEquals(listOf("update", "unlock", "update"), gateway.calls)
        assertEquals("New" to "carol", vm.rows().single().let { it.issuer to it.label })
        assertTrue(events.isEmpty())

        gateway.calls.clear()
        gateway.mutationFailures += VaultLockedException()
        gateway.mutationFailures += VaultLockedException()
        vm.updateAccount(id, "Newer", "dave")
        assertEquals(listOf("update", "unlock", "update"), gateway.calls)
        assertEquals(listOf<VaultEvent>(VaultEvent.UnlockToSave), events)
        assertEquals("New", vm.rows().single().issuer)
    }

    @Test
    fun `delete follows the retry rule`() = vaultTest {
        openVault(totp)
        val vm = viewModel()
        val events = events(vm)
        val id = vm.rows().single().id
        gateway.mutationFailures += VaultLockedException()
        gateway.mutationFailures += VaultLockedException()
        vm.deleteAccount(id)
        assertEquals(listOf("remove", "unlock", "remove"), gateway.calls)
        assertEquals(listOf<VaultEvent>(VaultEvent.UnlockToSave), events)
        assertEquals(1, vm.rows().size)

        gateway.calls.clear()
        gateway.mutationFailures += VaultLockedException()
        vm.deleteAccount(id)
        assertEquals(listOf("remove", "unlock", "remove"), gateway.calls)
        assertEquals(VaultUiState.Empty, vm.state.value)
    }

    @Test
    fun `edit changes issuer and label only, secret and settings stay`() = vaultTest {
        openVault(totp)
        val vm = viewModel()
        val before = gateway.session.accounts().single()
        vm.updateAccount(before.id, "New", "carol")
        val after = gateway.session.accounts().single()
        assertEquals(before.copy(issuer = "New", label = "carol", secret = before.secret), after.copy(secret = before.secret))
        assertTrue(before.secret.contentEquals(after.secret))
        assertEquals(listOf("update"), gateway.calls)
    }

    @Test
    fun `delete removes the account once`() = vaultTest {
        openVault(totp)
        val vm = viewModel()
        vm.deleteAccount(vm.rows().single().id)
        assertEquals(listOf("remove"), gateway.calls)
        assertEquals(VaultUiState.Empty, vm.state.value)
    }

    @Test
    fun `copy on a HOTP row with no generated code copies nothing and fails quietly`() = vaultTest {
        openVault(hotp)
        val vm = viewModel()
        val events = events(vm)
        vm.copy(vm.rows().single().id)
        assertTrue(clipboard.copied.isEmpty())
        assertTrue(events.isEmpty())
    }

    @Test
    fun `a generated HOTP code shows until the lock`() = vaultTest {
        openVault(hotp)
        val vm = viewModel()
        val id = vm.rows().single().id
        assertNull(vm.rows().single().code)
        vm.generateHotp(id)
        assertEquals("755 224", vm.rows().single().code)
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals("755 224", vm.rows().single().code)
        vm.copy(id)
        assertEquals(listOf("755224"), clipboard.copied)
        vm.lock()
        assertEquals(VaultUiState.Locked, vm.state.value)
        vm.unlock()
        assertNull(vm.rows().single().code)
    }

    @Test
    fun `generateHotp retries once after a lock`() = vaultTest {
        openVault(hotp)
        val vm = viewModel()
        val events = events(vm)
        val id = vm.rows().single().id
        gateway.mutationFailures += VaultLockedException()
        vm.generateHotp(id)
        assertEquals(listOf("nextHotp", "unlock", "nextHotp"), gateway.calls)
        assertEquals("755 224", vm.rows().single().code)
        assertTrue(events.isEmpty())
    }

    @Test
    fun `the nudge shows with accounts and no backup, and dismissing hides it for a week`() = vaultTest {
        openVault(totp)
        val vm = viewModel()
        assertTrue(vm.showNudge.value)
        vm.dismissNudge()
        assertFalse(vm.showNudge.value)
        assertEquals(clock() + NUDGE_HIDE_MILLIS, prefs.nudgeHiddenUntil)
    }

    @Test
    fun `no nudge while locked`() = vaultTest {
        gateway.stored = emptyList()
        val vm = viewModel()
        assertFalse(vm.showNudge.value)
    }

    @Test
    fun `the ticker sleeps while the app is in the background and resumes on return`() = vaultTest {
        openVault(totp)
        val vm = viewModel()
        advanceTimeBy(2_000)
        runCurrent()
        assertTrue(ticks >= 2)
        vm.appLeft()
        val atLeave = ticks
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(atLeave, ticks, "the ticker woke while the app was in the background")
        vm.appReturned()
        runCurrent()
        advanceTimeBy(1_000)
        runCurrent()
        assertTrue(ticks > atLeave, "the ticker did not resume on return")
        assertIs<VaultUiState.Unlocked>(vm.state.value)
    }

    @Test
    fun `copying a generated HOTP code after a lock copies nothing and shows Locked`() = vaultTest {
        openVault(hotp)
        val vm = viewModel()
        val id = vm.rows().single().id
        vm.generateHotp(id)
        gateway.session.lock()
        vm.copy(id)
        assertTrue(clipboard.copied.isEmpty(), "a code was copied from a locked vault")
        assertEquals(VaultUiState.Locked, vm.state.value)
    }

    @Test
    fun `the clipboard is still cleared after the view model is gone`() = vaultTest {
        openVault(totp)
        val store = ViewModelStore()
        val vm = ViewModelProvider.create(store, viewModelFactory { initializer { viewModel() } })[VaultViewModel::class]
        vm.copy(vm.rows().single().id)
        assertEquals(1, clipboard.copied.size)
        store.clear()
        advanceTimeBy(CLIPBOARD_CLEAR_MILLIS)
        runCurrent()
        assertEquals(clipboard.copied, clipboard.cleared)
    }

    @Test
    fun `ensureUnlocked on an open vault is true without a prompt`() = vaultTest {
        openVault(totp)
        val vm = viewModel()
        assertTrue(vm.ensureUnlocked())
        assertEquals(emptyList(), gateway.calls)
    }

    @Test
    fun `ensureUnlocked on no vault creates it`() = vaultTest {
        val vm = viewModel()
        assertTrue(vm.ensureUnlocked())
        assertEquals(listOf("unlock"), gateway.calls)
        assertEquals(VaultUiState.Empty, vm.state.value)
    }

    @Test
    fun `ensureUnlocked on a locked vault unlocks it`() = vaultTest {
        openVault(totp)
        gateway.session.lock()
        val vm = viewModel()
        assertTrue(vm.ensureUnlocked())
        assertEquals(1, vm.rows().size)
    }

    @Test
    fun `ensureUnlocked with a cancelled prompt is false, stays put and emits nothing`() = vaultTest {
        val vm = viewModel()
        val events = events(vm)
        gateway.unlockFailures += VaultAuthRequiredException()
        assertFalse(vm.ensureUnlocked())
        assertEquals(VaultUiState.NoVault, vm.state.value)
        assertEquals(emptyList(), events)
    }

    @Test
    fun `ensureUnlocked with a lost key is false and needs a reset`() = vaultTest {
        gateway.stored = emptyList()
        val vm = viewModel()
        gateway.unlockFailures += VaultKeyLostException()
        assertFalse(vm.ensureUnlocked())
        assertEquals(VaultUiState.NeedsReset, vm.state.value)
    }

    @Test
    fun `ensureUnlocked with an unexpected failure is false with the generic message`() = vaultTest {
        val vm = viewModel()
        val events = events(vm)
        gateway.unlockFailures += IllegalStateException("boom")
        assertFalse(vm.ensureUnlocked())
        assertEquals(listOf<VaultEvent>(VaultEvent.Failed(app.rustmfa.android.R.string.vault_error_generic)), events)
    }

    @Test
    fun `requestAdd unlocks and raises openAdd`() = vaultTest {
        openVault(totp)
        gateway.session.lock()
        val vm = viewModel()
        assertFalse(vm.openAdd.value)
        vm.requestAdd()
        runCurrent()
        assertTrue(vm.openAdd.value)
        assertEquals(1, vm.rows().size)
        vm.addOpened()
        assertFalse(vm.openAdd.value)
    }

    @Test
    fun `requestAdd with a cancelled prompt leaves openAdd false`() = vaultTest {
        val vm = viewModel()
        gateway.unlockFailures += VaultAuthRequiredException()
        vm.requestAdd()
        runCurrent()
        assertFalse(vm.openAdd.value)
        assertEquals(VaultUiState.NoVault, vm.state.value)
    }

    @Test
    fun `a second requestAdd while the prompt is open shows no second prompt`() = vaultTest {
        val vm = viewModel()
        val gate = CompletableDeferred<Unit>()
        gateway.unlockGate = gate
        try {
            vm.requestAdd()
            vm.requestAdd()
            runCurrent()
            assertEquals(listOf("unlock"), gateway.calls)
        } finally {
            gate.complete(Unit)
        }
        runCurrent()
        assertTrue(vm.openAdd.value)
    }

    /** A view model whose stored vault cannot be opened (the key is lost). */
    private fun brokenVault(files: BackupFiles = NoFiles, restore: RestoreFlow = RestoreFlow(gateway, cpu = main)): VaultViewModel {
        gateway.stored = emptyList()
        val vm = viewModel(files, restore)
        gateway.unlockFailures += VaultKeyLostException()
        vm.unlock()
        assertEquals(VaultUiState.NeedsReset, vm.state.value)
        gateway.calls.clear()
        return vm
    }

    @Test
    fun `startNewVault resets once and ends in NoVault`() = vaultTest {
        val vm = brokenVault()
        vm.startNewVault()
        assertEquals(listOf("reset"), gateway.calls)
        assertEquals(VaultUiState.NoVault, vm.state.value)
        assertNull(gateway.stored)
    }

    @Test
    fun `a failing reset leaves NeedsReset with an error event`() = vaultTest {
        val vm = brokenVault()
        val events = events(vm)
        gateway.resetFailures += IOException("cannot delete")
        vm.startNewVault()
        assertEquals(VaultUiState.NeedsReset, vm.state.value)
        assertEquals(listOf<VaultEvent>(VaultEvent.Failed(app.rustmfa.android.R.string.vault_new_failed)), events)
    }

    @Test
    fun `startNewVault cancels an unlock in flight before the reset`() = vaultTest {
        val vm = brokenVault()
        gateway.unlockGate = CompletableDeferred()
        vm.unlock()
        vm.startNewVault()
        assertEquals(listOf("unlock", "unlock-cancelled", "reset"), gateway.calls)
        assertEquals(VaultUiState.NoVault, vm.state.value)
    }

    @Test
    fun `a prompt dismissed for the reset counts as cancelled for its caller`() = vaultTest {
        val vm = brokenVault()
        gateway.unlockGate = CompletableDeferred()
        val opened = async { vm.ensureUnlocked() }
        vm.startNewVault()
        assertFalse(opened.await())
        assertEquals(listOf("unlock", "unlock-cancelled", "reset"), gateway.calls)
    }

    @Test
    fun `NeedsReset survives refresh`() = vaultTest {
        val vm = brokenVault()
        vm.refresh()
        assertEquals(VaultUiState.NeedsReset, vm.state.value)
    }

    @Test
    fun `startNewVault does nothing unless the state is NeedsReset`() = vaultTest {
        val none = viewModel()
        assertEquals(VaultUiState.NoVault, none.state.value)
        none.startNewVault()
        openVault(totp)
        val open = viewModel()
        assertIs<VaultUiState.Unlocked>(open.state.value)
        open.startNewVault()
        assertFalse("reset" in gateway.calls)
        assertEquals(1, open.rows().size)
    }

    @Test
    fun `restoreConfirm does nothing unless the state is NeedsReset`() = vaultTest {
        val none = viewModel(CountingFiles(), restoreFlow())
        assertEquals(VaultUiState.NoVault, none.state.value)
        none.restoreStart(BackupViewModelTest.fakeUri(), "correct-horse-9".toCharArray())
        assertEquals(RestoreState.Decrypted, none.restore.state.value)
        none.restoreConfirm()
        openVault(totp)
        val open = viewModel(CountingFiles(), restoreFlow())
        open.restoreStart(BackupViewModelTest.fakeUri(), "correct-horse-9".toCharArray())
        assertEquals(RestoreState.Decrypted, open.restore.state.value)
        open.restoreConfirm()
        assertFalse("reset" in gateway.calls)
        assertEquals(1, open.rows().size)
    }

    private val backupAccounts = listOf(totp, hotp)
    private var handedOut: List<OtpAccount>? = null

    private fun restoreFlow() = RestoreFlow(
        gateway,
        decrypt = { _, pass ->
            gateway.calls += "decrypt:${String(pass)}"
            backupAccounts.map { it.copy(secret = it.secret.copyOf()) }.also { handedOut = it }
        },
        cpu = main,
    )

    private class CountingFiles : BackupFiles {
        val reads = mutableListOf<Int>()

        override suspend fun read(uri: Uri, maxBytes: Int): ByteArray {
            reads += maxBytes
            return byteArrayOf(1)
        }

        override suspend fun write(uri: Uri, bytes: ByteArray) = error("unused")

        override suspend fun isEmpty(uri: Uri): Boolean = error("unused")

        override suspend fun delete(uri: Uri) = error("unused")
    }

    @Test
    fun `a restore reads with the cap, decrypts before the reset and shows the restored rows`() = vaultTest {
        val files = CountingFiles()
        val vm = brokenVault(files, restoreFlow())
        val pass = "correct-horse-9".toCharArray()
        vm.restoreStart(BackupViewModelTest.fakeUri(), pass)
        assertEquals(listOf(MAX_BACKUP_BYTES), files.reads)
        assertEquals(RestoreState.Decrypted, vm.restore.state.value)
        assertEquals(listOf("decrypt:correct-horse-9"), gateway.calls)
        assertTrue(pass.all { it == Char(0) })
        assertEquals(VaultUiState.NeedsReset, vm.state.value)
        vm.restoreConfirm()
        assertEquals(listOf("decrypt:correct-horse-9", "reset", "unlock", "import"), gateway.calls)
        assertEquals(RestoreState.Done(app.rustmfa.vault.ImportResult(2, 0)), vm.restore.state.value)
        assertEquals(2, vm.rows().size)
    }

    @Test
    fun `restoreConfirm cancels an unlock in flight before the reset`() = vaultTest {
        val vm = brokenVault(CountingFiles(), restoreFlow())
        vm.restoreStart(BackupViewModelTest.fakeUri(), "correct-horse-9".toCharArray())
        gateway.unlockGate = CompletableDeferred()
        vm.unlock()
        vm.restoreConfirm()
        assertEquals(listOf("decrypt:correct-horse-9", "unlock", "unlock-cancelled", "reset", "unlock", "import"), gateway.calls)
        assertEquals(2, vm.rows().size)
    }

    @Test
    fun `a cancelled prompt after the reset is FinishPending, then restoreFinish imports`() = vaultTest {
        val vm = brokenVault(CountingFiles(), restoreFlow())
        val events = events(vm)
        vm.restoreStart(BackupViewModelTest.fakeUri(), "correct-horse-9".toCharArray())
        gateway.unlockFailures += VaultAuthRequiredException()
        vm.restoreConfirm()
        assertEquals(RestoreState.FinishPending, vm.restore.state.value)
        assertEquals(VaultUiState.NoVault, vm.state.value)
        assertTrue(events.isEmpty(), "a cancelled prompt is no error")
        vm.restoreFinish()
        assertEquals(2, vm.rows().size)
        assertEquals(1, gateway.calls.count { it == "reset" })
    }

    @Test
    fun `restoreAbandon zeroes the kept list`() = vaultTest {
        val vm = brokenVault(CountingFiles(), restoreFlow())
        vm.restoreStart(BackupViewModelTest.fakeUri(), "correct-horse-9".toCharArray())
        gateway.unlockFailures += VaultAuthRequiredException()
        vm.restoreConfirm()
        vm.restoreAbandon()
        assertEquals(RestoreState.Idle, vm.restore.state.value)
        assertTrue(handedOut!!.all { a -> a.secret.all { it == 0.toByte() } })
    }

    @Test
    fun `clearing the view model zeroes a kept list`() = vaultTest {
        val store = ViewModelStore()
        val restore = restoreFlow()
        gateway.stored = emptyList()
        val vm = ViewModelProvider.create(store, viewModelFactory { initializer { viewModel(CountingFiles(), restore) } })[VaultViewModel::class]
        vm.restoreStart(BackupViewModelTest.fakeUri(), "correct-horse-9".toCharArray())
        assertEquals(RestoreState.Decrypted, restore.state.value)
        store.clear()
        assertTrue(handedOut!!.all { a -> a.secret.all { it == 0.toByte() } })
        assertNull(restore.pendingList)
    }
}
