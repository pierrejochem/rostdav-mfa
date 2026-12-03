package app.rustmfa.android.vault

import app.rustmfa.vault.VaultAuthRequiredException
import app.rustmfa.vault.VaultKeyLostException
import java.security.KeyStoreException
import java.security.UnrecoverableKeyException
import javax.crypto.IllegalBlockSizeException
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame

/** The cases that need no Android class; the Android exception types are covered in the instrumented tests. */
class UnwrapFailureMappingTest {
    private fun unrecoverable() = UnrecoverableKeyException("key invalidated").apply { initCause(KeyStoreException()) }

    @Test
    fun `an unrecoverable key is lost`() {
        assertIs<VaultKeyLostException>(mapUnwrapFailure(unrecoverable()))
    }

    @Test
    fun `an unrecoverable key wrapped in another exception is lost`() {
        assertIs<VaultKeyLostException>(mapUnwrapFailure(RuntimeException(unrecoverable())))
    }

    @Test
    fun `an unrelated exception is returned unchanged`() {
        val e = IllegalStateException("other")
        assertSame(e, mapUnwrapFailure(e))
    }

    @Test
    fun illegalBlockSizeOnApi28AsksForAuth() {
        // API 28 reports a closed authentication window on doFinal as IllegalBlockSizeException
        assertIs<VaultAuthRequiredException>(mapUnwrapFailure(IllegalBlockSizeException(), sdkInt = 28))
        assertIs<VaultAuthRequiredException>(
            mapUnwrapFailure(RuntimeException(IllegalBlockSizeException()), sdkInt = 28),
        )
        val e = IllegalBlockSizeException()
        assertSame(e, mapUnwrapFailure(e, sdkInt = 29))
    }

    @Test
    fun transientFailureIsNotKeyLost() {
        val e = unrecoverable()
        assertSame(e, mapUnwrapFailure(e, isTransient = { true }))
        assertIs<VaultKeyLostException>(mapUnwrapFailure(unrecoverable(), isTransient = { false }))
    }

    @Test
    fun theDefaultTransientCheckIsFalseOffDevice() {
        assertFalse(isTransientKeystoreFailure(unrecoverable()))
    }
}
