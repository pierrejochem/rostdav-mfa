package app.rustmfa.android.vault

import app.rustmfa.vault.BlobStore
import app.rustmfa.vault.EncryptedSeedStore
import app.rustmfa.vault.KeyWrapper
import app.rustmfa.vault.OtpAccount
import app.rustmfa.vault.OtpType
import app.rustmfa.vault.SeedStore
import app.rustmfa.vault.VaultKeyLostException
import app.rustmfa.vault.VaultLockedException
import app.rustmfa.vault.VaultAuthRequiredException
import app.rustmfa.vault.VaultSession
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

class VaultRepositoryTest {
    private val events = mutableListOf<String>()
    private var now = 0L

    private val store =
        object : SeedStore {
            override suspend fun load(): List<OtpAccount> {
                events += "load"
                return emptyList()
            }

            override suspend fun save(accounts: List<OtpAccount>) {}

            override suspend fun exists(): Boolean = false

            override suspend fun reset() {
                events += "store.reset"
            }

            override fun lock() {
                events += "store.lock"
            }
        }
    private val session = VaultSession(store, { now })

    private fun repository(
        authenticate: suspend () -> Unit = { events += "auth" },
        exists: suspend () -> Boolean = { false },
    ) = VaultRepository(session, authenticate, exists)

    @Test
    fun `hasVault delegates to exists`() = runTest {
        assertTrue(repository(exists = { true }).hasVault())
        assertFalse(repository(exists = { false }).hasVault())
    }

    @Test
    fun `unlock authenticates before the store loads`() = runTest {
        val repo = repository()
        repo.unlock()
        assertEquals(listOf("auth", "load"), events)
        assertTrue(session.isUnlocked)
    }

    @Test
    fun `a failed authentication leaves the session locked and the store untouched`() = runTest {
        val repo = repository(authenticate = { throw VaultAuthRequiredException() })
        assertFailsWith<VaultAuthRequiredException> { repo.unlock() }
        assertFalse(session.isUnlocked)
        assertFalse("load" in events)
    }

    @Test
    fun `unlock while unlocked does not prompt again`() = runTest {
        val repo = repository()
        repo.unlock()
        repo.unlock()
        assertEquals(1, events.count { it == "auth" })
        assertEquals(1, events.count { it == "load" })
    }

    @Test
    fun `leaving for 60 seconds locks the session`() = runTest {
        val repo = repository()
        repo.unlock()
        repo.appLeft()
        now = 60_000
        repo.appReturned()
        assertFalse(session.isUnlocked)
    }

    @Test
    fun `returning before the limit keeps it unlocked`() = runTest {
        val repo = repository()
        repo.unlock()
        repo.appLeft()
        now = 59_999
        repo.appReturned()
        assertTrue(session.isUnlocked)
    }

    @Test
    fun `lock locks the session`() = runTest {
        val repo = repository()
        repo.unlock()
        repo.lock()
        assertFalse(session.isUnlocked)
    }

    @Test
    fun `reset delegates and the next unlock authenticates once and opens`() = runTest {
        val repo = repository()
        repo.unlock()
        events.clear()
        repo.reset()
        assertFalse(session.isUnlocked)
        assertEquals(listOf("store.reset"), events)
        events.clear()
        repo.unlock()
        assertEquals(listOf("auth", "load"), events)
        assertTrue(session.isUnlocked)
    }

    @Test
    fun `reset cancels a waiting unlock`() = runTest {
        val repo = repository(authenticate = { awaitCancellation() })
        val unlocking = async { repo.unlock() }
        runCurrent()
        withTimeout(1_000) { repo.reset() }
        assertFailsWith<CancellationException> { unlocking.await() }
        assertFalse(session.isUnlocked)
        assertEquals(listOf("store.reset"), events)
    }

    /** In-memory Keystore stand-in: the key bytes themselves play the wrapped key. */
    private class MemoryKeys : KeyWrapper {
        var key: ByteArray? = null
        var createCalls = 0

        override suspend fun hasKey() = key != null

        override suspend fun create(dataKey: ByteArray) {
            createCalls++
            key = dataKey.copyOf()
        }

        override suspend fun unwrap(): ByteArray = key?.copyOf() ?: throw VaultKeyLostException()

        override suspend fun destroy() {
            key = null
        }
    }

    private class MemoryBlobs : BlobStore {
        var bytes: ByteArray? = null
        /** Models a blocking read (Keystore or disk I/O) that does not respond to cancellation promptly. */
        var readGate: CompletableDeferred<Unit>? = null
        var readEntered = false

        override suspend fun read(): ByteArray? {
            readEntered = true
            readGate?.let { withContext(NonCancellable) { it.await() } }
            return bytes?.copyOf()
        }

        override suspend fun write(bytes: ByteArray) {
            this.bytes = bytes.copyOf()
        }

        override suspend fun clear() {
            bytes = null
        }
    }

    private val account = OtpAccount("x", OtpType.TOTP, "Acme", "alice", byteArrayOf(1, 2, 3, 4, 5))

    @Test
    fun `two overlapping unlocks prompt once and create the key once`() = runTest {
        val keys = MemoryKeys()
        val vault = VaultSession(EncryptedSeedStore(keys, MemoryBlobs()), { now })
        val gate = CompletableDeferred<Unit>()
        var prompts = 0
        val repo = VaultRepository(vault, {
            prompts++
            gate.await()
        }, { false })
        val first = async { repo.unlock() }
        val second = async { repo.unlock() }
        runCurrent()
        gate.complete(Unit)
        first.await()
        second.await()
        assertEquals(1, prompts)
        assertEquals(1, keys.createCalls)
        assertTrue(vault.isUnlocked)
    }

    @Test
    fun `reset waits for an unlock that is inside the load and runs last`() = runTest {
        val keys = MemoryKeys()
        val blobs = MemoryBlobs()
        val existing = VaultSession(EncryptedSeedStore(keys, blobs), { now })
        existing.open()
        existing.add(account)
        existing.lock()

        val store = EncryptedSeedStore(keys, blobs)
        val vault = VaultSession(store, { now })
        val repo = VaultRepository(vault, {}, { false })
        val readGate = CompletableDeferred<Unit>()
        blobs.readGate = readGate
        val unlocking = async { repo.unlock() }
        val resetting = try {
            runCurrent()
            assertTrue(blobs.readEntered)
            val started = async { repo.reset() }
            runCurrent()
            // the load is still reading, so reset must still wait for the gate
            assertFalse(started.isCompleted)
            assertTrue(keys.key != null)
            started
        } finally {
            // release the non-cancellable read even when an assertion fails, or runTest waits for it forever
            readGate.complete(Unit)
        }
        unlocking.join()
        resetting.await()
        blobs.readGate = null

        // reset ran last: no wrapped key, no blob, session locked, no data key in the store
        assertEquals(null, keys.key)
        assertEquals(null, blobs.bytes)
        assertFalse(vault.isUnlocked)
        assertFailsWith<VaultLockedException> { store.save(emptyList()) }

        repo.unlock()
        val added = vault.add(account)
        val reloaded = VaultSession(EncryptedSeedStore(keys, blobs), { now })
        reloaded.open()
        assertEquals(listOf(added), reloaded.accounts())
    }

    /** A store whose load fails with auth-required while [failing] is true, as on API 28 after a confirmed prompt. */
    private class AuthFailingStore : SeedStore {
        var failing = true

        override suspend fun load(): List<OtpAccount> {
            if (failing) throw VaultAuthRequiredException()
            return emptyList()
        }

        override suspend fun save(accounts: List<OtpAccount>) {}

        override suspend fun exists(): Boolean = false

        override suspend fun reset() {}
    }

    @Test
    fun `a second auth-required after a successful prompt is marked afterPrompt`() = runTest {
        val repo = VaultRepository(VaultSession(AuthFailingStore(), { now }), {}, { false })
        assertFalse(assertFailsWith<VaultAuthRequiredException> { repo.unlock() }.afterPrompt)
        assertTrue(assertFailsWith<VaultAuthRequiredException> { repo.unlock() }.afterPrompt)
    }

    @Test
    fun `on API 29 and above auth-required after a prompt never reports a lost key`() = runTest {
        val repo = VaultRepository(VaultSession(AuthFailingStore(), { now }), {}, { false }, sdkInt = 29)
        assertFalse(assertFailsWith<VaultAuthRequiredException> { repo.unlock() }.afterPrompt)
        repeat(5) { assertTrue(assertFailsWith<VaultAuthRequiredException> { repo.unlock() }.afterPrompt) }
    }

    @Test
    fun `a third auth-required after a successful prompt reports a lost key`() = runTest {
        val repo = VaultRepository(VaultSession(AuthFailingStore(), { now }), {}, { false }, sdkInt = 28)
        assertFailsWith<VaultAuthRequiredException> { repo.unlock() }
        assertFailsWith<VaultAuthRequiredException> { repo.unlock() }
        val lost = assertFailsWith<VaultKeyLostException> { repo.unlock() }
        assertTrue(lost.cause is VaultAuthRequiredException)
    }

    @Test
    fun `a successful unlock resets the count`() = runTest {
        val store = AuthFailingStore()
        val vault = VaultSession(store, { now })
        val repo = VaultRepository(vault, {}, { false })
        assertFailsWith<VaultAuthRequiredException> { repo.unlock() }
        assertFailsWith<VaultAuthRequiredException> { repo.unlock() }
        store.failing = false
        repo.unlock()
        assertTrue(vault.isUnlocked)
        vault.lock()
        store.failing = true
        assertFalse(assertFailsWith<VaultAuthRequiredException> { repo.unlock() }.afterPrompt)
    }

    @Test
    fun `a cancelled prompt does not count`() = runTest {
        var cancels = 2
        val repo = VaultRepository(VaultSession(AuthFailingStore(), { now }), {
            if (cancels > 0) {
                cancels--
                throw VaultAuthRequiredException()
            }
        }, { false })
        assertFailsWith<VaultAuthRequiredException> { repo.unlock() }
        assertFailsWith<VaultAuthRequiredException> { repo.unlock() }
        assertFalse(assertFailsWith<VaultAuthRequiredException> { repo.unlock() }.afterPrompt)
    }

    @Test
    fun `reset clears the count`() = runTest {
        val repo = VaultRepository(VaultSession(AuthFailingStore(), { now }), {}, { false })
        assertFailsWith<VaultAuthRequiredException> { repo.unlock() }
        repo.reset()
        assertFalse(assertFailsWith<VaultAuthRequiredException> { repo.unlock() }.afterPrompt)
    }
}
