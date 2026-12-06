package app.rustmfa.android.vault

import android.os.Build
import app.rustmfa.vault.ImportResult
import app.rustmfa.vault.OtpAccount
import app.rustmfa.vault.VaultAuthRequiredException
import app.rustmfa.vault.VaultKeyLostException
import app.rustmfa.vault.VaultSession
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The app's entry to the vault: [unlock] makes the user authenticate (opening the Keystore window), then loads the
 * session. [authenticate] throws `VaultAuthRequiredException` when the user cancels or fails.
 *
 * [unlock] and [reset] are serialised by a mutex: two overlapping unlocks show one prompt and create one key, and
 * a reset never runs between an unlock's load and its install (which would leave the session open under a
 * destroyed key). [reset] does not wait behind an unlock whose prompt is showing: it first cancels the running
 * unlock (its prompt closes and that unlock ends with a `CancellationException`), then takes the mutex. [lock],
 * [appLeft] and [appReturned] never take the mutex.
 */
class VaultRepository(
    val session: VaultSession,
    private val authenticate: suspend () -> Unit,
    private val exists: suspend () -> Boolean,
    private val sdkInt: Int = Build.VERSION.SDK_INT,
) : VaultGateway {
    private val gate = Mutex()

    /** The job of the unlock that holds [gate], so [reset] can cancel it. */
    @Volatile private var unlockJob: Job? = null

    /**
     * Auth-required failures of the load in a row, each after a prompt that succeeded. On API 28 and below a
     * confirmed fingerprint can still leave the key unusable, so without this count the user is prompted forever.
     * Guarded by [gate].
     */
    private var authFailuresAfterPrompt = 0

    override val isUnlocked: Boolean get() = session.isUnlocked

    /** True when a vault is stored. Needs no authentication and never decrypts. */
    override suspend fun hasVault(): Boolean = exists()

    /**
     * Does nothing when the session is already unlocked, so no second prompt appears. A concurrent [reset] cancels
     * the calling coroutine, not only the prompt.
     *
     * When the prompt succeeds but the load still needs authentication, the second such failure in a row is thrown
     * with `afterPrompt = true`, and on API 28 and below the third as `VaultKeyLostException`; on newer versions a
     * failure after a prompt is a passing Keystore glitch, never a lost key, and stays `afterPrompt`. A cancelled or failed prompt does not
     * count; a successful unlock and [reset] clear the count.
     */
    override suspend fun unlock() {
        if (session.isUnlocked) return
        gate.withLock {
            // re-checked: an unlock that waited here behind another one finds the session open
            if (session.isUnlocked) return
            val job = currentCoroutineContext()[Job]
            unlockJob = job
            try {
                authenticate()
                try {
                    session.open()
                } catch (e: VaultAuthRequiredException) {
                    authFailuresAfterPrompt++
                    when {
                        authFailuresAfterPrompt >= 3 && sdkInt <= MAX_SDK_FOR_LOOP_GUARD -> throw VaultKeyLostException().apply { initCause(e) }
                        authFailuresAfterPrompt >= 2 ->
                            throw VaultAuthRequiredException(e.lockedOut, afterPrompt = true)
                        else -> throw e
                    }
                }
                authFailuresAfterPrompt = 0
            } finally {
                if (unlockJob === job) unlockJob = null
            }
        }
    }

    override fun appLeft() = session.appLeft()

    override fun appReturned() = session.appReturned()

    override fun lock() = session.lock()

    /** Deletes the vault and its key (for a restore or a new vault); the next [unlock] creates an empty one. */
    override suspend fun reset() {
        val running = unlockJob
        // never cancel the caller itself (a reset from inside the unlock coroutine)
        if (running != null && running !== currentCoroutineContext()[Job]) running.cancel()
        gate.withLock {
            authFailuresAfterPrompt = 0
            session.reset()
        }
    }

    override fun accounts(): List<OtpAccount> = session.accounts()

    override fun code(id: String, epochSeconds: Long): String = session.code(id, epochSeconds)

    override suspend fun nextHotp(id: String): String = session.nextHotp(id)

    override suspend fun import(accounts: List<OtpAccount>): ImportResult = session.import(accounts)

    override suspend fun update(account: OtpAccount) = session.update(account)

    override suspend fun remove(id: String) = session.remove(id)

    private companion object {
        /** The newest API level on which a confirmed prompt can still leave the key unusable. */
        const val MAX_SDK_FOR_LOOP_GUARD = 28
    }
}
