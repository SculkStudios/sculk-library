@file:OptIn(SculkExperimental::class)

package studio.sculk.config

import kotlinx.serialization.Serializable
import kotlinx.serialization.modules.EmptySerializersModule
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.SculkFailure
import studio.sculk.Secret
import studio.sculk.annotation.SculkExperimental
import studio.sculk.getOrThrow
import java.nio.file.Path
import kotlin.io.path.writeText

@Serializable
data class VoteKeys(val publicKey: String = "", @SecretValue val privateKey: String = "")

@Serializable
data class VoteReceiver(
    val port: Int = 8192,
    @Comment("Tokens by site.")
    @SecretValue
    val tokens: Map<String, String> = emptyMap(),
    val rsa: VoteKeys = VoteKeys(),
    val sink: Sink = Sink.Log(),
)

@Serializable
data class DoorCodes(@SecretValue val codes: Map<String, Int> = emptyMap(), @SecretValue val backups: List<String> = emptyList())

/** A value marked @SecretValue is a secret everywhere Sculk shows a configuration, while code reads it as text. */
class ConfigSecretValueTest {
    @TempDir
    lateinit var directory: Path

    private val file get() = directory.resolve("receiver.yml")

    private val written =
        """
        |config-version: 1
        |port: 8192
        |# Tokens by site.
        |tokens:
        |  default: hunter2-token
        |  env: ${'$'}{VOTE_TOKEN}
        |  none: ''
        |rsa:
        |  public-key: PUBLIC
        |  private-key: |-
        |    -----BEGIN PRIVATE KEY-----
        |    abcdef
        |    -----END PRIVATE KEY-----
        |sink:
        |  type: webhook
        |  url: https://example.com/hook # the hook
        |
        """.trimMargin()

    private fun load(): ConfigFile<VoteReceiver> {
        file.writeText(written)
        return SculkConfig.load<VoteReceiver>(file) { environment = { if (it == "VOTE_TOKEN") "from-env" else null } }.getOrThrow()
    }

    @Test
    fun `code reads a secret value as the text the file holds`() {
        val receiver = load().value

        assertEquals("hunter2-token", receiver.tokens["default"])
        assertEquals("from-env", receiver.tokens["env"])
        assertTrue(receiver.rsa.privateKey.startsWith("-----BEGIN"))
    }

    @Test
    fun `secret paths name every secret value in file order, sealed subtypes included, never a map key alone`() {
        val paths = load().secretPaths()

        assertEquals(listOf("tokens.default", "tokens.env", "tokens.none", "rsa.private-key", "sink.url"), paths)
    }

    @Test
    fun `redacted text replaces each secret and keeps comments, empty values and environment names`() {
        val text = load().redactedText()

        assertFalse("hunter2" in text, text)
        assertFalse("abcdef" in text, text)
        assertFalse("example.com" in text, text)
        assertTrue("# Tokens by site." in text, text)
        assertTrue("default: <redacted>" in text, text)
        assertTrue("env: \${VOTE_TOKEN}" in text, text)
        assertTrue("none: ''" in text, text)
        assertTrue("public-key: PUBLIC" in text, text)
        assertTrue("url: <redacted> # the hook" in text, text)
    }

    @Test
    fun `an editor sees a secret value as a secret with nothing in it`() {
        val fields = load().fields().associateBy { it.path }

        assertTrue(fields.getValue("tokens.default").secret)
        assertEquals("", fields.getValue("tokens.default").current)
        assertTrue(fields.getValue("rsa.private-key").secret)
        assertFalse(fields.getValue("rsa.public-key").secret)
    }

    @Test
    fun `a secret value the type rejects is never echoed in the failure`() {
        file.writeText("codes:\n  door: leaked-code\n")

        val failure = SculkConfig.load<DoorCodes>(file) as SculkFailure

        assertTrue("codes.door" in failure.message, failure.message)
        assertFalse("leaked-code" in failure.message, failure.message)
    }

    @Test
    fun `a secret value of the wrong shape is never echoed in the failure`() {
        file.writeText("backups: hidden-value\n")

        val failure = SculkConfig.load<DoorCodes>(file) as SculkFailure

        assertFalse("hidden-value" in failure.message, failure.message)
    }

    @Test
    fun `a type with a secret value property holds a secret, so its file is created owner-only`() {
        assertTrue(ConfigSchema.holdsSecret(VoteReceiver.serializer().descriptor, EmptySerializersModule()))
        assertTrue(ConfigSchema.holdsSecret(VoteKeys.serializer().descriptor, EmptySerializersModule()))
    }

    @Test
    fun `a typed secret is listed and redacted as a secret value is`() {
        file.writeText("port: 1\nsites:\n  example:\n    token: shh-secret\n")
        val config = SculkConfig.load<ReceiverSettings>(file).getOrThrow()

        assertEquals(listOf("sites.example.token"), config.secretPaths())
        assertFalse("shh-secret" in config.redactedText())
        assertEquals("shh-secret", config.value.sites.getValue("example").token.reveal())
        assertEquals(Secret.REDACTED, config.value.sites.getValue("example").token.toString())
    }
}
