package studio.sculk.doctor

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.snakeyaml.engine.v2.api.Dump
import org.snakeyaml.engine.v2.api.DumpSettings
import org.snakeyaml.engine.v2.api.LoadSettings
import org.snakeyaml.engine.v2.api.lowlevel.Parse
import org.snakeyaml.engine.v2.common.FlowStyle
import org.snakeyaml.engine.v2.common.ScalarStyle
import org.snakeyaml.engine.v2.exceptions.YamlEngineException
import studio.sculk.Secret
import java.time.Duration
import kotlin.random.Random

/** Secrets are written as `SEC…` and settings that must survive as `KEEP…`. */
class RedactorYamlTest {
    private fun check(yaml: String, vararg paths: String): String {
        val masked = Redactor.default.run { if (paths.isEmpty()) this else withSecretPaths(paths.toList()) }.yaml(yaml)
        assertFalse("SEC" in masked, "leaked from:\n$yaml\nto:\n$masked")
        Regex("KEEP\\w*").findAll(yaml).forEach { assertTrue(it.value in masked, "lost ${it.value} from:\n$yaml\nto:\n$masked") }
        return masked
    }

    @Test
    fun `a comment at the margin does not end a secret, and an entry switched off in it is masked too`() {
        assertEquals("tokens: <redacted>\nhost: KEEP", check("tokens:\n# main\n  topg: SEC1\n# spare\n  pmc: SEC2\nhost: KEEP"))
        assertEquals("webhooks: <redacted>\nhost: KEEP", check("webhooks:\n  - SEC1\n#  - SEC2\n  - SEC3\n#  - SEC4\nhost: KEEP"))
        check("password: # note\n# more\n  SEC1\nhost: KEEP")
        check("a:\n  tokens:\n  - SEC1\n  # note\n  - SEC2\n  host: KEEP1\n\n# KEEP2: the port\nport: KEEP3")
    }

    @Test
    fun `a quote inside a plain value or a message opens nothing`() {
        check("db:\n  password: k7,\"SEC!9w\nsmtp:\n  credentials:\n    - SEC0\ntokens:\n  - a \"SEC1\"\n  - SEC2\nport: KEEP")
        check("link-message: 'KEEP1\n\n  Your token: '\ntokens:\n  topg: 'SEC1 #a'\n  pmc: SEC2\nport: KEEP2")
        check("vote: \"[KEEP1] {player}, your token: \"\ntokens:\n  - SEC1\nport: KEEP2")
        check("help: |\n  token: \"\nport: KEEP1\npassword: ab:'SEC\nhost: KEEP2")
    }

    @Test
    fun `a secret path matches keys that a configuration quotes`() {
        check("servers:\n  play.example.org:\n    dsn: SEC1\n    port: KEEP", "servers.\"play.example.org\".dsn")
        check("servers:\n  eu:1:\n    dsn: SEC1\n  'a\"b':\n    dsn: SEC2", "servers.\"eu:1\".dsn", "servers.\"a\\\"b\".dsn")
        check("\uFEFFdsn: SEC1\nhost: KEEP", "dsn")
        check("server: &s\n  dsn: SEC1\n  port: KEEP\nother: *s", "other.dsn")
        check("base: &b\n  dsn: SEC1\nserver:\n  <<: *b\n  port: KEEP", "server.dsn")
        check("hooks:\n  - {name: a, url: SEC1}\n  - {name: b, url: SEC2}\nport: KEEP", "hooks[0].url")
        check("db: {main: {dsn: SEC1}}\nport: KEEP", "db.main.dsn")
    }

    @Test
    fun `a star in a secret path stands for one key of any name`() {
        val sites = "vote:\n  sites:\n    topg:\n      key: SEC1\n      url: KEEP1\n    play.example.org:\n      key: SEC2\n" +
            "  key: KEEP2\nkey: KEEP3"
        check(sites, "vote.sites.*.key")
        check("a: b: c\n$sites", "vote.sites.*.key")
        check("sites:\n  a:\n    b:\n      key: KEEP1\n    key: SEC1", "sites.*.key")
        check("sites:\n  a: SEC1\n  b:\n    c: SEC2\nport: KEEP", "sites.*")
        check("sites:\n  a:\n    - key: SEC1\n    - key: SEC2\n      id: KEEP", "sites.*[0].key")
        check("a:\n  x:\n    b:\n      y:\n        key: SEC1\n        id: KEEP", "a.*.b.*.key")
        check("a: b: c\nvote: {sites: {topg: {key: SEC1}}}\nport: KEEP", "vote.sites.*.key")
        check("a: b: c\nvote:\n  sites: {topg: {key: SEC1}}\n  other: {topg: {key: KEEP}}", "vote.sites.*.key")
        check("sites:\n  '*':\n    key: SEC1\n  a:\n    key: KEEP", "sites.\"*\".key")
        check("sites:\n  a*:\n    key: SEC1\n  ab:\n    key: KEEP", "sites.a*.key")
        check("sites:\n  '':\n    key: SEC1\n    id: KEEP", "sites.*.key")
    }

    @Test
    fun `a star in a secret path also stands for every entry of a list`() {
        val hooks = "hooks:\n  - name: KEEP1\n    url: SEC1\n  - url: SEC2\nurl: KEEP2"
        check(hooks, "hooks[*].url")
        check(hooks, "hooks.*.url")
        check("a: b: c\n$hooks", "hooks.*.url")
        check("sites:\n  - SEC1\n  - SEC2\nport: KEEP", "sites.*")
        check("hooks:\n  - {name: a, url: SEC1}\nport: KEEP", "hooks.*.url")
        check("a:\n  - b:\n      - key: SEC1\n    id: KEEP", "a.*.b.*.key")
    }

    @Test
    fun `a map in braces over several lines is masked when a key on any of them names a secret`() {
        check("db: {host: a, user: b,\n  ssl: true, license-key: SEC1}\nport: KEEP")
        check("tokens: [\nSEC1,\nSEC2]\nport: KEEP")
        check("json: '{\"token\": \"SEC1\", \"list\": [\"SEC2\"], \"secret\": [\"SEC3\"]}'\nport: KEEP")
        assertEquals("a: {b: [KEEP1, KEEP2]}", check("a: {b: [KEEP1, KEEP2]}"))
    }

    @Test
    fun `an anchor, a tag, an alias or an explicit key does not hide that a value is secret`() {
        check("password: &pw \"SEC1\nSEC2\"\nport: KEEP")
        check("password: !!str 'SEC1\nSEC2'\nport: KEEP")
        check("tokens: &t\n- SEC1\n- SEC2\nport: KEEP")
        check("shared: &a SEC1\npassword: *a\nport: KEEP")
        check("shared: &a SEC1\ntokens:\n  - [*a]\nport: KEEP")
        check("? password\n: SEC1\n? port\n: KEEP")
        check("\"pass\\u0077ord\": SEC1\nport: KEEP")
        assertEquals("? password\nport: KEEP", check("? password\nport: KEEP"))
    }

    @Test
    fun `names that join their words differently or hold odd characters are still secret`() {
        for (key in listOf("license_key", "licence_key", "api key", "passphrase", "pass", "DB-PWD", "access-key", "signing_key")) {
            check("$key: SEC1 SEC2\nport: KEEP")
        }
        for (key in listOf("license-key#1", "minecraft:license-key", "'it''s a license-key'", "\"a\\\"license-key\"")) {
            check("$key: SEC1\nport: KEEP")
        }
        check("compass: KEEP1\nlicense-key: SEC1\u2028SEC2\nport: KEEP2")
        check("motd: \"KEEP1 🎉🎉\"\npassword: SEC1\nport: KEEP2")
    }

    @Test
    fun `a setting switched off with a hash is masked, and a sentence about it is not cut short`() {
        check("# webhook: SEC1\n#credentials: SEC2 SEC3\n# credential: \"SEC4 SEC5\"\nport: KEEP")
        val sentence = "# credentials: the KEEP1 of the database\nport: KEEP2"
        assertEquals(sentence, check(sentence))
    }

    @Test
    fun `a section or a private key switched off with a hash is masked with the lines below it`() {
        assertEquals("# tokens: <redacted>\nport: KEEP", check("# tokens:\n#   topg: SEC1\n#\n#   pmc: SEC2\nport: KEEP"))
        check("#webhooks:\n#  - https://example.com/SEC1\n#KEEP1: 1\nport: KEEP2")
        check("# db:\n#   host: KEEP1\n#   credentials:\n#   - SEC1\n#   - SEC2\n#   port: KEEP2\nport: KEEP3")
        check("#credentials: |\r\n#  SEC1\r\n#  SEC2\r\n#port: KEEP1\r\nport: KEEP2")
        check("  # - credentials: SEC1 # old\nport: KEEP")
        check("# tokens:\n# KEEP1 are the sites you vote on\nport: KEEP2")
        check(
            "#signing: \"-----BEGIN PRIVATE KEY-----\n#  MIIEvQIBADANBgkqSEC1\n#  MIIEvQIBADANBgkqSEC2\n#  -----END PRIVATE KEY-----\"\nport: KEEP",
        )
    }

    @Test
    fun `short names of a password count as whole words, so other names that hold them stay`() {
        for (key in listOf("pass", "db_pass", "mysql-pass", "dbPass", "MYSQL_PASS", "mail.pass", "license", "auth", "auth-key", "jwt")) {
            check("$key: SEC1\nport: KEEP")
        }
        check("compass: KEEP1\nbattle-pass: KEEP2\nauthor: KEEP3\nlicenses-page: KEEP4")
    }

    @Test
    fun `an explicit key, a key behind an alias and the keys inside a key are read as the plugin reads them`() {
        check("? password\n# note\n: SEC1\nport: KEEP")
        check("? {credentials: SEC1}\n: a\nport: KEEP")
        check("name: &k credentials\n*k : SEC1\nport: KEEP")
        check("a: &x KEEP1\n---\nx: &x SEC1\npassword: *x\nport: KEEP2")
        check("Database:\n  DSN: SEC1\nport: KEEP", "database.dsn")
        check("signing: \"-----BEGIN PRIVATE KEY-----\n  MIIEvQIBADANBgkqSEC1\n  -----END PRIVATE KEY-----\"\nport: KEEP")
    }

    @Test
    fun `a secret typed without the space after its colon is masked, in a file that can be read and in one that cannot`() {
        for (key in listOf("credentials", "tokens", "passphrase")) {
            check("db:\n  $key:SEC1\nport: KEEP")
            check("db:\n  $key:SEC1\n  host: KEEP1\nport: KEEP2")
            check("host: KEEP1 $key: SEC1\nport: KEEP2")
            check("\"$key: SEC1\nport: KEEP")
            check("db: a: x, $key: SEC1}\nport: KEEP")
            check("a: b: c\n  $key:\n- SEC1\n- SEC2\nport: KEEP")
            check("$key:\u00A0SEC1\nport: KEEP")
        }
        assertEquals("url: https://example.com/KEEP", check("url: https://example.com/KEEP"))
    }

    @Test
    fun `a file cut off in an escape or with a section inside itself is hidden, not a failure`() {
        check("credentials: SEC1\nport: KEEP\nmotd: \"\\x")
        check("credentials: SEC1\nport: KEEP\nmotd: \"\\UFFFFFFFF\"")
        assertTimeoutPreemptively(Duration.ofSeconds(10)) { check("a: &a\n  b: *a\n  c: SEC1", "a.b", "db.b") }
    }

    @Test
    fun `a file that cannot be read as YAML hides whatever may belong to a secret`() {
        for (broken in listOf("\tbad: [", "a: b: c", "port: \"KEEP\" x")) {
            check("$broken\nlicense-key: |\nSEC1\nSEC2\nhost: KEEP")
            check("token: SEC1\nSEC2\nhost: KEEP\n$broken")
            check("$broken\npassword: \"SEC1\nSEC2: SEC3\"\nhost: KEEP")
            check("$broken\npassword: \"SEC1\ntokens:\n  a: \"SEC2\"\n  b: SEC3\nhost: KEEP")
            check("$broken\ndb: {host: a,\n  license-key: SEC1}\nhost: KEEP")
            check("$broken\ntokens:\n# main\n  a: SEC1\nhost: KEEP")
            check("$broken\nhooks:\n  - url: SEC1\n    name: KEEP", "hooks[0].url")
            check("$broken\ncredentials: |\n  a \"SEC1\n  SEC2\nhost: KEEP")
            check("$broken\ncredentials: &c 'SEC1\nSEC2'\nhost: KEEP")
            check("$broken\ncredentials:\n  - SEC1\n---\nhost: KEEP")
            check("$broken\na: {b: 1, dsn: SEC1}\nhost: KEEP", "a.dsn")
        }
    }

    @Test
    fun `a known secret is found in every form a file writes it`() {
        val values = listOf("SECa b SECc", "SECa'SECb", "SECa\"SECb", "SECa\\SECb", "SECaéé", "SECa\${SECb}x", "SECa\nSECb", "SECab c\n")
        val redactor = Redactor.default.withSecrets(values.map(::Secret))
        val dump = values.flatMap { value ->
            ScalarStyle.entries.map { style ->
                val settings = DumpSettings.builder().setDefaultScalarStyle(style).setWidth(10).setUseUnicodeEncoding(false).build()
                Dump(settings).dumpToString(mapOf("motd" to value))
            }
        }
        val written = dump + listOf("motd: 'x SECa b\n  SECc'", "motd: \"SECa$\${SECb}x\"")
        written.forEach { assertFalse("SEC" in redactor.yaml(it), "$it\n${redactor.yaml(it)}") }
        assertEquals("read <redacted>\r\n", redactor.text("read SECa\r\nSECb\r\n"))
        assertEquals("{\"motd\": \"<redacted>\"}", redactor.text("{\"motd\": \"SECa\\\"SECb\"}"))
    }

    @Test
    fun `no secret is left and no setting is lost in any file a YAML writer makes`() {
        repeat(3000) { seed ->
            val file = RandomFile(Random(seed))
            val yaml = file.write()
            val masked = Redactor.default.withSecretPaths(file.paths).yaml(yaml)
            val leaked = file.secrets.filter { it in masked }
            assertTrue(leaked.isEmpty(), "seed $seed leaked $leaked from:\n$yaml\nto:\n$masked")
            val lost = file.settings.filter { it in yaml && it !in masked && readable(yaml) }
            assertTrue(lost.isEmpty(), "seed $seed lost $lost from:\n$yaml\nto:\n$masked")

            val broken = Redactor.default.withSecretPaths(file.paths).yaml("a: b: c\n$yaml")
            val left = file.named.filter { it in broken }
            assertTrue(left.isEmpty(), "seed $seed leaked $left from the broken:\n$yaml\nto:\n$broken")
        }
    }

    @Test
    fun `a large or hostile file is masked in bounded time`() {
        val size = 1 shl 20
        fun fill(part: String) = part.repeat(size / part.length)
        val aliases = (1..40).joinToString("\n", "a0: &a0 [SEC]\n") { "a$it: &a$it [*a${it - 1}, *a${it - 1}]" }
        val files = listOf(
            fill("-----BEGIN PRIVATE KEY-----"),
            fill("[12:00:00] -----BEGIN PRIVATE KEY----- failed\n"),
            fill("- [x\n"),
            fill("- "),
            fill("["),
            fill("- \"x\n- 'y\n"),
            fill("a: {b: c, d: e}\n"),
            "{" + fill("a: b, ") + "}",
            "x://a:" + fill("a🎉"),
            "$aliases\npassword: *a40\na: *a40",
            "a: b: c\n" + fill("password: \"x\n"),
            fill("password: a\n"),
            fill("player:\n  token: abc\n").lines().mapIndexed { n, line -> line.replace("player", "player$n") }.joinToString("\n"),
            fill("# tokens:\n"),
            fill("# a:\n#  b\n"),
        )
        for (file in files) {
            assertTimeoutPreemptively(Duration.ofSeconds(20), { Redactor.default.yaml(file) }, file.take(40))
        }
    }

    // The writer breaks a few of these files itself, at line separators such as U+2028; those may lose settings.
    private fun readable(yaml: String): Boolean = try {
        Parse(LoadSettings.builder().build()).parseString(yaml).forEach { _ -> }
        true
    } catch (_: YamlEngineException) {
        false
    }

    /** A random document; the keys that hold its secrets either name one or are listed in [paths]. */
    private class RandomFile(private val random: Random) {
        val paths = ArrayList<String>()
        val secrets = ArrayList<String>()
        val named = ArrayList<String>()
        val settings = ArrayList<String>()
        private var count = 10

        fun write(): String {
            val dump = DumpSettings.builder()
                .setDefaultFlowStyle(FlowStyle.BLOCK)
                .setDefaultScalarStyle(ScalarStyle.entries.random(random))
                .setWidth(listOf(20, 80, 1000).random(random))
                .setUseUnicodeEncoding(random.nextBoolean())
                .setIndentWithIndicator(false)
                .build()
            return Dump(dump).dumpToString(section("", 0))
        }

        private fun section(path: String, depth: Int): Map<String, Any> = buildMap {
            repeat(1 + random.nextInt(5)) {
                val byName = random.nextInt(4) == 0
                val key = if (byName) NAMED.random(random) else PLAIN.random(random)
                if (key in this) return@repeat
                val at = if (path.isEmpty()) quote(key) else "$path.${quote(key)}"
                val byPath = !byName && random.nextInt(5) == 0
                if (byPath) paths += at
                this[key] = when {
                    byName || byPath -> secret(byName, 0)
                    depth < 3 && random.nextInt(3) == 0 -> section(at, depth + 1)
                    random.nextInt(5) == 0 -> List(1 + random.nextInt(3)) { text("KEEP", settings) }
                    else -> text("KEEP", settings)
                }
            }
        }

        private fun secret(byName: Boolean, depth: Int): Any = when (if (depth > 1) 0 else random.nextInt(5)) {
            1 -> List(1 + random.nextInt(3)) { secret(byName, depth + 1) }
            2 -> PLAIN.shuffled(random).take(1 + random.nextInt(3)).associateWith { secret(byName, depth + 1) }
            else -> text("SEC", secrets).also { if (byName) named += WORD.findAll(it).map(MatchResult::value) }
        }

        private fun text(tag: String, into: MutableList<String>): String = buildString {
            repeat(1 + random.nextInt(4)) {
                if (random.nextInt(3) == 0) append(BITS.random(random))
                val word = "$tag${count++}z"
                into += word
                append(word)
                if (random.nextInt(2) == 0) append(BITS.random(random))
            }
        }

        private fun quote(key: String) =
            if (key.all { it.isLetterOrDigit() || it == '-' }) key else "\"" + key.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

        private companion object {
            val WORD = Regex("SEC\\d+z")
            val NAMED = listOf("password", "db-token", "license_key", "credentials", "my webhook", "license-key#1")
            val PLAIN = listOf("host", "port", "dsn", "42", "play.example.org", "eu:1", "it's", "a\"b", "{x}", "- x", "a: b", "é", "#x")
            val BITS = listOf(
                " ", "\n", "\n\n", "  ", "'", "\"", " #", ": ", ":\n", "- ", "\n- ", "\n  ", "\\", "\t", ", ", "{", "}", "[", "]",
                ",\"", ":'", "[\"", "{'", "\nhost: z\n", "\n#c\n",
                "|", ">", "&a ", "*a", "!", "? ", "%", "é", "🎉", "\u2028", "\u0085", "---\n",
            )
        }
    }
}
