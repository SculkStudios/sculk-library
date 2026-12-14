package studio.sculk.votifier

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.SculkFailure
import studio.sculk.getOrThrow
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyPairGenerator
import java.util.Base64
import kotlin.io.path.readText
import kotlin.io.path.writeText

class VotifierKeysTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun `saved keys are bare base64 files in NuVotifier's layout and load back as the same pair`() {
        KEYS.save(directory).getOrThrow()

        val publicText = directory.resolve("public.key").readText()
        val privateText = directory.resolve("private.key").readText()
        assertEquals(KEYS.publicKeyText, publicText)
        assertTrue(Base64.getDecoder().decode(privateText).isNotEmpty())
        assertFalse(publicText.contains("BEGIN"))
        assertEquals(KEYS, VotifierKeys.load(directory).getOrThrow())
    }

    @Test
    fun `keys written by NuVotifier with a trailing newline load`() {
        directory.resolve("public.key").writeText(KEYS.publicKeyText + "\n")
        directory.resolve("private.key").writeText(privateBase64() + "\r\n")

        assertEquals(KEYS, VotifierKeys.load(directory).getOrThrow())
    }

    @Test
    fun `PEM-armoured keys parse to the same pair`() {
        val publicPem = "-----BEGIN PUBLIC KEY-----\n${KEYS.publicKeyText.chunked(64).joinToString("\n")}\n-----END PUBLIC KEY-----\n"
        val privatePem = "-----BEGIN PRIVATE KEY-----\n${privateBase64().chunked(64).joinToString("\n")}\n-----END PRIVATE KEY-----\n"

        assertEquals(KEYS, VotifierKeys.parse(publicPem, privatePem).getOrThrow())
    }

    @Test
    fun `a pair given as a KeyPair is accepted only when it is RSA-2048 and belongs together`() {
        val generator = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }
        val first = generator.generateKeyPair()
        val second = generator.generateKeyPair()
        val small = KeyPairGenerator.getInstance("RSA").apply { initialize(1024) }.generateKeyPair()

        assertEquals(first.public, VotifierKeys.of(first).getOrThrow().publicKey)
        assertInstanceOf(SculkFailure.InvalidInput::class.java, VotifierKeys.of(java.security.KeyPair(first.public, second.private)))
        assertInstanceOf(SculkFailure.InvalidInput::class.java, VotifierKeys.of(small))
    }

    @Test
    fun `text that is not a key is a failure that never repeats the text`() {
        val failure = assertInstanceOf(SculkFailure.InvalidInput::class.java, VotifierKeys.parse(KEYS.publicKeyText, "not-a-key-AAAA"))

        assertFalse(failure.describe().contains("not-a-key"))
        assertFalse(failure.describe().contains(KEYS.publicKeyText))
    }

    @Test
    fun `loading from a directory without keys is a failure`() {
        assertInstanceOf(SculkFailure.OperationFailed::class.java, VotifierKeys.load(directory))
    }

    @Test
    fun `loadOrGenerate makes a pair once and then keeps it`() {
        val made = VotifierKeys.loadOrGenerate(directory.resolve("rsa")).getOrThrow()

        assertEquals(made, VotifierKeys.loadOrGenerate(directory.resolve("rsa")).getOrThrow())
    }

    @Test
    fun `loadOrGenerate refuses a directory holding only one of the two files`() {
        KEYS.save(directory).getOrThrow()
        Files.delete(directory.resolve("private.key"))

        assertInstanceOf(SculkFailure.InvalidInput::class.java, VotifierKeys.loadOrGenerate(directory))
        assertFalse(Files.exists(directory.resolve("private.key")))
    }

    @Test
    fun `the string form shows a fingerprint and no key material`() {
        assertEquals("VotifierKeys(RSA-2048, ${KEYS.fingerprint})", KEYS.toString())
        assertEquals(16, KEYS.fingerprint.length)
    }

    private fun privateBase64(): String = Base64.getEncoder().encodeToString(KEYS.privateKey.encoded)

    private companion object {
        val KEYS: VotifierKeys = VotifierKeys.generate()
    }
}
