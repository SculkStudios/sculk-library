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
    fun `mixed percent escapes and partly overlapping secrets leave no fragments`() {
        val redactor = Redactor.default.withSecrets(listOf(Secret("foo/bar:baz"), Secret("bar:bazqux")))
        assertEquals("<redacted>", redactor.text("foo%2fbar%3Abaz"))
        assertEquals("<redacted>", redactor.text("foo/bar:bazqux"))
        assertEquals("FOO%2fbar%3Abaz", redactor.text("FOO%2fbar%3Abaz"))
    }

    @Test
    fun `escaped quotes inside a credential do not expose the rest of its value`() {
        val text = """PASSWORD="some\" quoted & secret" token='a''b c' after"""
        assertEquals("PASSWORD=<redacted> token=<redacted> after", Redactor.default.text(text))
    }

    @Test
    fun `whole known values win over patterns and substrings in either registration order`() {
        val secrets = listOf(Secret("hunter2"), Secret("hunter2&more, please"), Secret("token=unseen;tail"))
        for (order in listOf(secrets, secrets.reversed())) {
            val redactor = Redactor.default.withSecrets(order)
            assertEquals("password=<redacted> <redacted>", redactor.text("password=hunter2&more, please token=unseen;tail"))
            assertEquals("<redacted>", redactor.text("hunter2%26more%2C+please"))
            assertEquals("<redacted>", redactor.text("hunter2%26more%2c%20please"))
            assertEquals("HUNTER2", redactor.text("HUNTER2"))
        }
    }

    @Test
    fun `URL passwords can omit the user and contain slashes and at signs`() {
        for (credentials in listOf(":hunter2", "user:p@ss/word", ":p/word@abc")) {
            assertEquals("REDIS://<redacted>@cache:6379/0", Redactor.default.text("REDIS://$credentials@cache:6379/0"))
        }
        val ordinary = "http://server:8080/docs/@alex https://example.org/users/@alex name@example.org"
        assertEquals(ordinary, Redactor.default.text(ordinary))
    }

    @Test
    fun `Discord webhooks are masked across schemes and hosts but ordinary links survive`() {
        for (url in listOf("http://eu.discordapp.com/api/webhooks/1/abc", "HTTPS://A.B.DISCORD.COM/api/v10/webhooks/1/abc")) {
            assertEquals("hook <redacted>", Redactor.default.text("hook $url"))
        }
        val ordinary = "https://notdiscord.com/api/webhooks/1/x https://discord.com/channels/1"
        assertEquals(ordinary, Redactor.default.text(ordinary))
    }

    @Test
    fun `nested list keys and every continuation of a secret scalar are masked`() {
        val yaml = "hooks:\n  -   'Credential': 'first\n        last'\n      site: A\n  - - TOKEN: >2-\n        private\nnext: ok"
        assertEquals(
            "hooks:\n  -   'Credential': <redacted>\n      site: A\n  - - TOKEN: <redacted>\nnext: ok",
            Redactor.default.yaml(yaml),
        )
        val plain = "password: first\n  rest\nsite: ok"
        assertEquals("password: <redacted>\nsite: ok", Redactor.default.yaml(plain))
        assertEquals("tokens: <redacted>\nsite: ok", Redactor.default.yaml("tokens:\n- first\n- second\nsite: ok"))
    }

    @Test
    fun `a quoted secret is masked to its closing quote however its lines are indented`() {
        val double = "password: \"first \\\" line\nsecond: line\n\nthird\" # note\nhost: db"
        assertEquals("password: <redacted>\nhost: db", Redactor.default.yaml(double))
        val single = "a:\n  token: 'it''s\nsecond'\n  host: db\nhooks: [{token: 'x\ny'}]\nnext: ok"
        assertEquals("a:\n  token: <redacted>\n  host: db\nhooks: <redacted>\nnext: ok", Redactor.default.yaml(single))
        val below = "password:\n  \"first\nsecond\"\nhost: db"
        assertEquals("password: <redacted>\nhost: db", Redactor.default.yaml(below))
    }

    @Test
    fun `quotes inside a block scalar, a comment or a word do not hide the settings after a secret`() {
        for (secret in listOf("password: |\n  \"open", "password: don't", "password: x # \"open", "password:\n\"host\": a")) {
            val masked = Redactor.default.yaml("$secret\nport: 5432")
            assertTrue(masked.endsWith("\nport: 5432"), masked)
        }
        assertEquals("password: <redacted>\n\"host\": a", Redactor.default.yaml("password:\n\"host\": a"))
    }

    @Test
    fun `a private key is masked whole in any text, whatever its key is named and even when it is cut off`() {
        val body = List(26) { "MIIEvQIBADANBgkqhkiG9w0BAQEFAASCBKcwggSjAgEAAoIBAQC7${'a' + it}+/=" }
        for (kind in listOf("", "RSA ", "ENCRYPTED ")) {
            val begin = "-----BEGIN ${kind}PRIVATE KEY-----"
            val pem = "$begin\n${body.joinToString("\n")}\n-----END ${kind}PRIVATE KEY-----"
            assertEquals("read <redacted> from disk", Redactor.default.text("read $pem from disk"))
            assertEquals("secret=<redacted> x", Redactor.default.text("secret=${pem.replace("\n", "\\n")} x"))
            assertEquals("signing: <redacted>\nhost: db", Redactor.default.yaml("signing: $pem\nhost: db"))
            assertEquals("private-key: <redacted>\nhost: db", Redactor.default.yaml("private-key: $pem\nhost: db"))
            for (quote in listOf("'", "\"")) {
                for (lineBreak in listOf("\n", "\r\n", "\n\n")) {
                    val yaml = "private-key: $quote$pem$quote\nhost: db".replace("\n", lineBreak)
                    val masked = Redactor.default.yaml(yaml).lines().filter { it.isNotBlank() }
                    assertEquals(listOf("private-key: <redacted>", "host: db"), masked)
                }
            }
            val cut = Redactor.default.text("$begin\n${body.joinToString("\n")}\nthe next log line")
            assertEquals("<redacted>\nthe next log line", cut)
        }
        val certificate = "-----BEGIN CERTIFICATE-----\nMIIB\n-----END CERTIFICATE-----"
        assertEquals(certificate, Redactor.default.text(certificate))
        val blank = "\n".repeat(50_000)
        assertEquals("<redacted>${blank}end", Redactor.default.text("-----BEGIN PRIVATE KEY-----${blank}end"))
    }

    @Test
    fun `long unrelated lines and deeply nested lists do not exhaust the stack`() {
        val text = "https://" + "sub.".repeat(20000) + "example.com"
        assertEquals(text, Redactor.default.text(text))
        val prefix = "- ".repeat(20000)
        assertEquals(prefix + "token: <redacted>", Redactor.default.yaml(prefix + "token: private"))
    }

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
    fun `credentials in logs, JSON and TOML are masked however the name and the value are written`() {
        val masked = listOf(
            "{\"token\": \"SEC1\", \"port\": 1}",
            "{\"token\": [\"SEC1\", \"SEC2\"], \"port\": 1}",
            "{\"tokens\": {\"a\": \"SEC1\"}, \"port\": 1}",
            "{\"webhookUrl\":\"https://hooks.example.com/SEC1\",\"port\": 1}",
            "DB_PASSWORD=SEC1 port", "DB_PASS=SEC1 port", "PGPASSWORD=SEC1 port", "-Dpassword=SEC1 port", "accessToken=SEC1 port",
            "authtoken=SEC1 port", "passphrase=SEC1 port", "license_key=SEC1 port", "password=[a]SEC1 port", "password={a}SEC1 port",
            "Authorization: Basic SEC1 port", "Authorization: Bot SEC1 port", "Authorization: Bearer SEC1 port",
            "password = \"\"\"SEC1\nSEC2\"\"\" port",
        )
        masked.forEach { text ->
            val out = Redactor.default.text(text)
            assertTrue("SEC" !in out && "port" in out && "<redacted>" in out, "$text -> $out")
        }
        assertEquals("password=<redacted>", Redactor.default.text("password=\"SEC1 SEC2"))
        val login = "Access denied for user 'votes'@'10.0.0.5' (using password: YES)"
        listOf(login, "Unexpected token: END_OBJECT at line 3", "compass: north", "battle-pass: 5", "{token} is missing").forEach { text ->
            assertEquals(text, Redactor.default.text(text))
        }
    }

    @Test
    fun `a secret in a properties or env file is masked over all its lines`() {
        val pem = "-----BEGIN PRIVATE KEY-----\nMIIEvQIBADANBgkqSEC1\n-----END PRIVATE KEY-----"
        val files = mapOf(
            "SIGNING=\"$pem\"\nPORT=1" to "SIGNING=\"<redacted>\"\nPORT=1",
            "PRIVATE_KEY=$pem\nPORT=1" to "PRIVATE_KEY=<redacted>\nPORT=1",
            "CREDENTIALS=\"SEC1\nSEC2\" # SEC3\nPORT=1" to "CREDENTIALS=<redacted>\nPORT=1",
            "credentials=SEC1\\\n  SEC2\nport=1" to "credentials=<redacted>\nport=1",
            "#credentials=SEC1 SEC2\nport=1" to "#credentials=<redacted>\nport=1",
            // The quote that is never closed must not cover the secret below it.
            "MOTD=\"it's\nCREDENTIALS=SEC1\nPORT=1" to "MOTD=\"it's\nCREDENTIALS=<redacted>\nPORT=1",
            "credentials=\nport=1" to "credentials=\nport=1",
        )
        for ((text, masked) in files) {
            for (name in listOf(".env", ".env.production", "server.properties", "SERVER.PROPERTIES.bak")) {
                assertEquals(masked, Redactor.default.file(name, text), name)
            }
        }
        for (name in listOf("config.yaml", "Config.YML", "config.yml~", "config.yml_old", "config.yml-backup")) {
            assertEquals("credentials: <redacted>\nport: 1", Redactor.default.file(name, "credentials:\n  a: SEC1\nport: 1"), name)
        }
    }

    @Test
    fun `more secret key words and patterns add to the defaults`() {
        val redactor = Redactor.default.withSecretKeys(listOf("Salt")).withPatterns(listOf(Regex("""lic-\d+""")))

        assertEquals("hash-salt: <redacted>\nowner: <redacted>", redactor.yaml("hash-salt: pepper\nowner: lic-42"))
        assertTrue("salt" in redactor.secretKeys)
        assertThrows<IllegalArgumentException> { Redactor.default.withSecretKeys(listOf(" ")) }
        assertThrows<IllegalArgumentException> { Redactor.default.withSecretPaths(listOf("")) }
    }

    @Test
    fun `a secret inside a one-line map or list is masked with the whole of it`() {
        val masked = Redactor.default.yaml(
            """
            database: {user: shop, "password": hunter22, pool: 4}
            hooks:
              - {name: votes, token: abc123def}
              - [plain, {api-key: zzz999}]
            json: {"a":1,"secret":"s3cr3t!"}
            limits: {max: 4, names: [a, b]}
            spread: {user: shop, password: first,
              other: second}
            after: kept
            """.trimIndent(),
        )
        listOf("hunter22", "abc123def", "zzz999", "s3cr3t!", "first", "second").forEach { assertFalse(it in masked, masked) }
        assertTrue("limits: {max: 4, names: [a, b]}" in masked, masked)
        assertTrue("after: kept" in masked, masked)
    }
}
