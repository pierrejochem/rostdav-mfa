package app.rustmfa.android.vault

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlinx.coroutines.test.runTest

/** The ordering `KeystoreKeyWrapper.destroy` relies on: the second step always runs, the first error wins. */
class RunBothTest {
    @Test
    fun `both steps run when neither fails`() = runTest {
        val ran = mutableListOf<String>()
        runBoth({ ran += "first" }, { ran += "second" })
        assertContentEquals(listOf("first", "second"), ran)
    }

    @Test
    fun `the second step runs when the first fails, and the first error is thrown`() = runTest {
        val first = IllegalStateException("delete")
        var secondRan = false
        val thrown = assertFailsWith<IllegalStateException> { runBoth({ throw first }, { secondRan = true }) }
        assertSame(first, thrown)
        assertEquals(true, secondRan)
        assertEquals(0, thrown.suppressed.size)
    }

    @Test
    fun `when both fail the second error is suppressed on the first`() = runTest {
        val first = IllegalStateException("delete")
        val second = RuntimeException("clear")
        val thrown = assertFailsWith<IllegalStateException> { runBoth({ throw first }, { throw second }) }
        assertSame(first, thrown)
        assertContentEquals(arrayOf<Throwable>(second), thrown.suppressed)
    }

    @Test
    fun `a failure of only the second step is thrown`() = runTest {
        val second = RuntimeException("clear")
        assertSame(second, assertFailsWith<RuntimeException> { runBoth({}, { throw second }) })
    }
}
