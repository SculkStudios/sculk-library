@file:OptIn(SculkExperimental::class)

package studio.sculk.config

import kotlinx.serialization.Serializable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.Secret
import studio.sculk.annotation.SculkExperimental
import studio.sculk.getOrThrow
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText

@Serializable
data class SignedHook(val url: String = "", val token: ConfigSecret = Secret(""), @SecretValue val key: String = "")

@Serializable
data class HookGroup(val hooks: List<SignedHook> = emptyList())

@Serializable
data class SignedHooks(
    val list: List<SignedHook> = emptyList(),
    val named: Map<String, SignedHook> = emptyMap(),
    val groups: Map<String, List<SignedHook>> = emptyMap(),
    val spare: List<SignedHook>? = null,
    val fallback: HookGroup? = null,
)

/** A copied entry copies the file's own text: placeholders stay placeholders and secrets stay masked and as written. */
class ConfigEditCopyTest {
    @TempDir
    lateinit var directory: Path

    private val file get() = directory.resolve("hooks.yml")

    private val env = mapOf(
        "HOOK_URL" to "https://leak.example/abc",
        "HOOK_TOKEN" to "tok-s3cret",
        "HOOK_KEY" to "key-s3cret",
        "PRIZE_URL" to "https://leak.example/prize",
    )

    private val leaked = listOf("leak.example", "tok-s3cret", "key-s3cret")

    private fun hooks(): ConfigFile<SignedHooks> {
        file.writeText(
            """
            |list:
            |  - url: ${'$'}{HOOK_URL}
            |    token: ${'$'}{HOOK_TOKEN}
            |    key: ${'$'}{HOOK_KEY}
            |named:
            |  main:
            |    url: ${'$'}{HOOK_URL}
            |    token: ${'$'}{HOOK_TOKEN}
            |    key: written-key
            |
            """.trimMargin(),
        )
        return SculkConfig.load<SignedHooks>(file) { environment = env::get }.getOrThrow()
    }

    private fun assertMasked(fields: Map<String, ConfigField>, entry: String) {
        val url = fields.getValue("$entry.url")
        assertEquals("\${HOOK_URL}", url.current, entry)
        assertTrue(url.fromEnvironment, entry)
        listOf("token", "key").forEach { name ->
            val secret = fields.getValue("$entry.$name")
            assertTrue(secret.secret && secret.current.isEmpty(), "$entry.$name")
        }
    }

    private fun assertNothingLeaked(text: String) = leaked.forEach { assertFalse(it in text, text) }

    private fun reloaded(): SignedHooks = SculkConfig.load<SignedHooks>(file) { environment = env::get }.getOrThrow().value

    @Test
    fun `a copied list entry keeps its placeholders in the file and its secrets masked in the preview`() {
        val config = hooks()
        val edits = listOf(ConfigEdit.Copy("list[0]", "list[1]"))
        val fields = config.fields(edits).getOrThrow().associateBy { it.path }
        assertMasked(fields, "list[1]")
        assertNothingLeaked(fields.values.joinToString { it.current })

        val updated = config.update(edits).getOrThrow()
        assertEquals("https://leak.example/abc", updated.list[1].url, "code reads the copy as the environment supplies it")
        val text = file.readText()
        assertNothingLeaked(text)
        assertEquals(3, Regex("\\$\\{HOOK_TOKEN}").findAll(text).count(), text)
        assertEquals(2, Regex("\\$\\{HOOK_KEY}").findAll(text).count(), text)
        assertEquals(updated, reloaded())
    }

    @Test
    fun `a copied map entry keeps its placeholders and its written secret as written`() {
        val config = hooks()
        val edits = listOf(ConfigEdit.Copy("named.main", "named.backup"), ConfigEdit.Copy("list[0]", "named.from-list"))
        val fields = config.fields(edits).getOrThrow().associateBy { it.path }
        assertMasked(fields, "named.backup")
        assertMasked(fields, "named.from-list")
        assertNothingLeaked(fields.values.joinToString { it.current })

        val updated = config.update(edits).getOrThrow()
        assertEquals(listOf("main", "backup", "from-list"), updated.named.keys.toList())
        val text = file.readText()
        assertNothingLeaked(text)
        assertEquals(4, Regex("\\$\\{HOOK_URL}").findAll(text).count(), text)
        assertEquals(2, Regex("key: written-key").findAll(text).count(), text)
        assertEquals(updated, reloaded())
    }

    @Test
    fun `a copy into an entry the same change adds, clears away or fills keeps its placeholders`() {
        val config = hooks()
        val edits = listOf(
            ConfigEdit.Insert("groups.new"),
            ConfigEdit.Copy("list[0]", "groups.new[0]"),
            ConfigEdit.Remove("named.main"),
            ConfigEdit.Copy("list[0]", "named.main"),
            ConfigEdit.Copy("list[0]", "spare[0]"),
            ConfigEdit.Insert("fallback"),
            ConfigEdit.Copy("list[0]", "fallback.hooks[0]"),
        )
        val fields = config.fields(edits).getOrThrow().associateBy { it.path }
        listOf("groups.new[0]", "named.main", "spare[0]", "fallback.hooks[0]").forEach { assertMasked(fields, it) }

        val updated = config.update(edits).getOrThrow()
        val text = file.readText()
        assertNothingLeaked(text)
        assertFalse("written-key" in text, "the removed entry's text is not copied: $text")
        assertEquals(5, Regex("\\$\\{HOOK_KEY}").findAll(text).count(), text)
        assertEquals(updated, reloaded())
    }

    @Test
    fun `a duplicated webhook shows and saves its placeholder, never the environment's value`() {
        file.writeText("hooks:\n  - url: \${HOOK_URL}\n    token: \${HOOK_TOKEN}\n")
        val config = SculkConfig.load<PrizesFile>(file) { environment = env::get }.getOrThrow()
        val edits = listOf(ConfigEdit.Copy("hooks[0]", "hooks[1]"))
        val url = config.fields(edits).getOrThrow().single { it.path == "hooks[1].url" }
        assertEquals("url=\${HOOK_URL} env=true", "url=${url.current} env=${url.fromEnvironment}")

        config.update(edits).getOrThrow()
        val text = file.readText()
        assertFalse("https://leak.example/abc" in text, text)
        assertFalse("tok-s3cret" in text, text)
        assertEquals(2, Regex("token: \\$\\{HOOK_TOKEN}").findAll(text).count(), text)
    }

    @Test
    fun `an entry replaced or inserted from editor text stays literal beside a copy`() {
        val config = hooks()
        val updated = config.update(
            listOf(
                ConfigEdit.Copy("list[0]", "list[1]"),
                ConfigEdit.Replace("list[1]", SignedHook.serializer(), SignedHook("\${PRIZE_URL}", Secret("\${HOOK_TOKEN}"))),
                ConfigEdit.Set("list[0].url", "\${PRIZE_URL}"),
                ConfigEdit.Insert("groups.x"),
                ConfigEdit.Insert("groups.x[0]"),
                ConfigEdit.Set("groups.x[0].url", "\${HOOK_URL}"),
            ),
        ).getOrThrow()
        assertEquals("\${PRIZE_URL}", updated.list[0].url)
        assertEquals("\${PRIZE_URL}", updated.list[1].url)
        assertEquals("\${HOOK_TOKEN}", updated.list[1].token.reveal())
        assertEquals("\${HOOK_URL}", updated.groups.getValue("x")[0].url)
        assertNothingLeaked(file.readText())
        assertEquals(updated, reloaded())
    }
}
