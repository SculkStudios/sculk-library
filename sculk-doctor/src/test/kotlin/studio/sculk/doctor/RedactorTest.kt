package studio.sculk.doctor

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.Secret

class RedactorTest {
    private val config = """
        |# Where votes are stored.
        |database:
        |  url: mysql://votes:hunter2@db:3306/votes
        |  password: "s3cr3t-pass"
        |discord:
        |  webhook: https://discord.com/api/webhooks/123/abcDEF
        |  channel: votes
        |tokens:
        |  minecraftmp: tok-one
        |  topg: tok-two
        |private-key: |
        |  -----BEGIN KEY-----
        |  MIIEabc
        |  -----END KEY-----
        |rewards:
        |  - name: diamond
        |    weight: 2
        |shop:
        |  max-items: 5
        |
    """.trimMargin()

    @Test
    fun `a YAML value under a secret key is masked, and its comments and other keys stay as written`() {
        val masked = Redactor.default.yaml(config)

        listOf("hunter2", "s3cr3t-pass", "abcDEF", "tok-one", "tok-two", "MIIEabc", "BEGIN KEY").forEach { secret ->
            assertFalse(secret in masked, masked)
        }
        assertTrue("# Where votes are stored." in masked, masked)
        assertTrue("  url: mysql://<redacted>@db:3306/votes" in masked, masked)
        assertTrue("  password: <redacted>" in masked, masked)
        assertTrue("  webhook: <redacted>" in masked, masked)
        assertTrue("  channel: votes" in masked, masked)
        assertTrue("tokens: <redacted>\nprivate-key: <redacted>\nrewards:" in masked, masked)
        assertTrue("  - name: diamond\n    weight: 2\nshop:\n  max-items: 5\n" in masked, masked)
        assertTrue(masked.endsWith("max-items: 5\n"), masked)
    }

    @Test
    fun `a secret path from a configuration file masks a value whose key names no secret, in every list entry`() {
        val yaml = "database:\n  dsn: plain-text-dsn\nhooks:\n  - url: https://example.com/a\n  - url: https://example.com/b\n"

        val masked = Redactor.default.withSecretPaths(listOf("database.dsn", "hooks[0].url")).yaml(yaml)

        assertEquals("database:\n  dsn: <redacted>\nhooks:\n  - url: <redacted>\n  - url: <redacted>\n", masked)
    }

    @Test
    fun `a secret the plugin holds is masked wherever it appears, and a short one is not searched for`() {
        val redactor = Redactor.default.withSecrets(listOf(Secret("hunter2-long"), Secret("abc")))

        assertEquals("connecting with <redacted> as abc", redactor.text("connecting with hunter2-long as abc"))
    }

    @Test
    fun `plain text is masked by value only, so a key that names a secret keeps an ordinary value`() {
        val text = "token=abc123 and webhook https://discord.com/api/webhooks/1/x\nsecret-word: banana"

        assertEquals("token=<redacted> and webhook <redacted>\nsecret-word: banana", Redactor.default.text(text))
        assertEquals("secret-word: <redacted>", Redactor.default.file("notes.yml", "secret-word: banana"))
        assertEquals("secret-word: banana", Redactor.default.file("notes.txt", "secret-word: banana"))
    }

    @Test
    fun `more secret key words and patterns add to the defaults`() {
        val redactor = Redactor.default.withSecretKeys(listOf("Salt")).withPatterns(listOf(Regex("""lic-\d+""")))

        assertEquals("hash-salt: <redacted>\nowner: <redacted>", redactor.yaml("hash-salt: pepper\nowner: lic-42"))
        assertTrue("salt" in redactor.secretKeys)
        assertThrows<IllegalArgumentException> { Redactor.default.withSecretKeys(listOf(" ")) }
        assertThrows<IllegalArgumentException> { Redactor.default.withSecretPaths(listOf("")) }
    }
}
