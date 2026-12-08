package studio.sculk

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class SecretPolicyTest {
    private val strong = Secret("0123456789abcdef0123456789abcdef")
    private val weak = Secret("hunter2hunter2")

    @Test
    fun `a secret of 32 bytes passes and a shorter one is refused without echoing it`() {
        assertEquals(strong, SecretPolicy.check(strong, "network secret").getOrThrow())
        val failure = assertInstanceOf(SculkFailure.InvalidInput::class.java, SecretPolicy.check(weak, "network secret"))
        assertTrue("14 bytes" in failure.describe(), failure.describe())
        assertFalse("hunter2" in failure.describe())
        assertTrue("openssl rand" in failure.describe())
    }

    @Test
    fun `length counts UTF-8 bytes, not characters`() {
        assertTrue(SecretPolicy.check(Secret("é".repeat(16)), "key") is SculkResult.Success)
    }

    @Test
    fun `require throws for settings built in code and never echoes the secret`() {
        val error = assertThrows<IllegalArgumentException> { SecretPolicy.require(weak, "web secret") }
        assertFalse("hunter2" in error.message.orEmpty())
        assertEquals(strong, SecretPolicy.require(strong, "web secret"))
    }

    @Test
    fun `derived keys differ per domain, so one secret never signs the same bytes for two purposes`() {
        val network = SecretPolicy.derive(strong, "sculk-network/1")
        val cache = SecretPolicy.derive(strong, "sculk-cache/1")
        assertEquals(32, network.size)
        assertFalse(network.contentEquals(cache))
        assertTrue(network.contentEquals(SecretPolicy.derive(strong, "sculk-network/1")))
    }
}
