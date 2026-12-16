package studio.sculk.votifier

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.SculkFailure
import studio.sculk.Secret
import studio.sculk.getOrThrow
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import kotlin.io.path.writeText

/** Reading the files an installed NuVotifier leaves, in the layout it writes them. */
class NuVotifierInstallTest {
    @TempDir
    lateinit var folder: Path

    private fun config(text: String) {
        folder.resolve("config.yml").writeText(text.trimIndent())
    }

    @Test
    fun `a folder without a config is no install, not a failure`() {
        assertNull(NuVotifierInstall.read(folder).getOrThrow())
    }

    @Test
    fun `host, port, tokens and the key pair are read as NuVotifier wrote them`() {
        config(
            """
            host: 0.0.0.0
            port: 8193
            disable-v1-protocol: false
            tokens:
              default: abc123
              MinecraftServers: "xyz789"
            forwarding:
              method: none
            """,
        )
        KEYS.save(folder.resolve("rsa")).getOrThrow()

        val install = requireNotNull(NuVotifierInstall.read(folder).getOrThrow())
        assertEquals("0.0.0.0", install.host)
        assertEquals(8193, install.port)
        assertEquals(setOf("default", "MinecraftServers"), install.tokens.keys)
        assertEquals("xyz789", install.tokens.getValue("MinecraftServers").reveal())
        assertEquals(KEYS, install.keys)
        assertTrue(install.acceptsV1)
        assertTrue(install.problems.isEmpty())
    }

    @Test
    fun `a bad port and half a key pair are problems that never quote a secret`() {
        config(
            """
            port: lots
            tokens:
              default: abc123
            """,
        )
        Files.createDirectories(folder.resolve("rsa"))
        folder.resolve("rsa/public.key").writeText(KEYS.publicKeyText)

        val install = requireNotNull(NuVotifierInstall.read(folder).getOrThrow())
        assertNull(install.port)
        assertNull(install.keys)
        assertEquals(2, install.problems.size)
        assertFalse(install.problems.any { "abc123" in it || KEYS.publicKeyText in it })
        assertFalse("abc123" in install.toString())
    }

    @Test
    fun `a config that is not YAML is a failure`() {
        config("tokens: [unclosed")
        assertInstanceOf(SculkFailure::class.java, NuVotifierInstall.read(folder))
    }

    @Test
    fun `a syntax error never quotes the offending line, which may hold a token`() {
        config(
            """
            tokens:
              default: "abc123
            port: 8192
            """,
        )
        val failure = assertInstanceOf(SculkFailure::class.java, NuVotifierInstall.read(folder))
        assertFalse("abc123" in failure.describe(), failure.describe())
        assertFalse("abc123" in (failure.cause?.message ?: ""), failure.cause?.message)
    }

    @Test
    fun `receiver settings keep protocol v1 off when NuVotifier switched it off`() {
        config(
            """
            port: 8192
            disable-v1-protocol: true
            """,
        )
        KEYS.save(folder.resolve("rsa")).getOrThrow()
        val install = requireNotNull(NuVotifierInstall.read(folder).getOrThrow())
        assertFalse(install.acceptsV1)

        val settings = install.toReceiverSettings(VoteReceiverSettings())
        assertFalse(settings.acceptV1, "a receiver taking over never reopens the protocol NuVotifier closed")
        assertTrue(settings.acceptV2)
        assertThrows(IllegalArgumentException::class.java) { install.toReceiverSettings(VoteReceiverSettings(acceptV2 = false)) }
    }

    @Test
    fun `the same pair in PEM and in bare base64 is the same key`() {
        KEYS.save(folder.resolve("rsa")).getOrThrow()
        config("port: 8192")
        val install = requireNotNull(NuVotifierInstall.read(folder).getOrThrow())
        val privateBase64 = Base64.getEncoder().encodeToString(KEYS.privateKey.encoded)
        val publicPem = "-----BEGIN PUBLIC KEY-----\n${KEYS.publicKeyText.chunked(64).joinToString("\n")}\n-----END PUBLIC KEY-----"
        val privatePem = "-----BEGIN PRIVATE KEY-----\n${privateBase64.chunked(64).joinToString("\n")}\n-----END PRIVATE KEY-----"

        assertTrue(install.hasSameKeys(VotifierKeys.parse(publicPem, privatePem).getOrThrow()))
        assertTrue(KEYS.matches(publicPem, privatePem))
        assertFalse(install.hasSameKeys(VotifierKeys.generate()))
        assertFalse(KEYS.matches(publicPem, "not a key"))
    }

    @Test
    fun `receiver settings take NuVotifier's bind, key and tokens and keep tokens only the plugin has`() {
        config(
            """
            host: 127.0.0.1
            port: 8200
            tokens:
              default: theirs
            """,
        )
        KEYS.save(folder.resolve("rsa")).getOrThrow()
        val install = requireNotNull(NuVotifierInstall.read(folder).getOrThrow())
        val limits = VoteReceiverLimits(maxConnections = 7)
        val tokens = mapOf("DEFAULT" to Secret("ours"), "planet" to Secret("kept"))
        val base = VoteReceiverSettings(tokens = tokens, acceptV1 = false, limits = limits, proxies = setOf("203.0.113.7"))

        val settings = install.toReceiverSettings(base)
        assertEquals(8200, settings.port)
        assertEquals("127.0.0.1", settings.host)
        assertEquals(KEYS, settings.keys)
        assertEquals(mapOf("planet" to "kept", "default" to "theirs"), settings.tokens.mapValues { it.value.reveal() })
        assertFalse(settings.acceptV1)
        assertTrue(settings.acceptV2)
        assertEquals(limits, settings.limits)
        assertEquals(setOf("203.0.113.7"), settings.proxies)
    }

    private companion object {
        val KEYS: VotifierKeys = VotifierKeys.generate()
    }
}
