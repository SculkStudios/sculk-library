package studio.sculk.licensing

import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode
import org.junit.jupiter.api.parallel.Isolated
import studio.sculk.SculkResult
import studio.sculk.failureOrNull
import java.security.NoSuchAlgorithmException
import java.security.PrivateKey
import java.security.Provider
import java.security.PublicKey
import java.security.Security
import java.security.SignatureSpi

@Isolated
@Execution(ExecutionMode.SAME_THREAD)
internal class Ed25519Test {
    @Test
    fun `the runtime verifies the known signature`() {
        assertEquals(SculkResult.ok(), Ed25519.checkRuntime())
    }

    @Test
    fun `a missing provider preserves the lookup failure while ordinary verification returns false`() {
        val providers = Security.getProviders().withIndex().filter { (_, provider) ->
            provider.getService("Signature", "Ed25519") != null || provider.getService("KeyFactory", "Ed25519") != null
        }
        try {
            providers.forEach { Security.removeProvider(it.value.name) }
            val case = vector("rfc8032-ed25519.json").getValue("cases").jsonArray.first().jsonObject
            assertFalse(Ed25519.verify(case.hex("public_key"), case.hex("message"), case.hex("signature")))
            val failure = Ed25519.checkRuntime().failureOrNull()
            assertInstanceOf(NoSuchAlgorithmException::class.java, failure?.cause)
        } finally {
            providers.forEach { Security.insertProviderAt(it.value, it.index + 1) }
        }
        assertEquals(SculkResult.ok(), Ed25519.checkRuntime())
    }

    @Test
    fun `a provider that rejects a correct signature fails the runtime check`() {
        val provider = object : Provider("RejectingEd25519", "1.0", "Test signature provider") {
            init {
                put("Signature.Ed25519", RejectingSignature::class.java.name)
            }
        }
        assertEquals(1, Security.insertProviderAt(provider, 1))
        try {
            val failure = Ed25519.checkRuntime().failureOrNull()
            assertInstanceOf(IllegalStateException::class.java, failure?.cause)
            assertTrue(failure?.message?.contains("rejected") == true)
        } finally {
            Security.removeProvider(provider.name)
        }
        assertEquals(SculkResult.ok(), Ed25519.checkRuntime())
    }

    class RejectingSignature : SignatureSpi() {
        override fun engineInitVerify(publicKey: PublicKey) = Unit

        override fun engineUpdate(b: Byte) = Unit

        override fun engineUpdate(b: ByteArray, off: Int, len: Int) = Unit

        override fun engineVerify(sigBytes: ByteArray): Boolean = false

        override fun engineInitSign(privateKey: PrivateKey): Nothing = throw UnsupportedOperationException()

        override fun engineSign(): ByteArray = throw UnsupportedOperationException()

        @Deprecated("Unused by Ed25519")
        override fun engineSetParameter(param: String, value: Any): Nothing = throw UnsupportedOperationException()

        @Deprecated("Unused by Ed25519")
        override fun engineGetParameter(param: String): Any = throw UnsupportedOperationException()
    }
}
