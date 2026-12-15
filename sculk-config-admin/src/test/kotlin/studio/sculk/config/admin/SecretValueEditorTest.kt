@file:OptIn(SculkExperimental::class)

package studio.sculk.config.admin

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.annotation.SculkExperimental
import studio.sculk.config.SculkConfig
import studio.sculk.config.SecretValue
import studio.sculk.getOrThrow
import java.nio.file.Path

@Serializable
data class TokensFile(@SecretValue val tokens: Map<String, String> = mapOf("default" to "hunter2-token"), val owner: String = "Daisy")

/** A setting the type marks @SecretValue is masked in the chest editor as a typed secret is. */
class SecretValueEditorTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun `an entry of a secret map shows as a secret and never its value`() = runTest {
        val tokens = SculkConfig.load<TokensFile>(directory.resolve("tokens.yml")).getOrThrow()
        val editor = EditorHarness(tokens, backgroundScope)

        editor.menu.click(editor.slotOf("tokens"))
        val lore = editor.lore("tokens.default")

        assertTrue(lore.none { "hunter2" in it }, lore.toString())
        assertEquals("(secret)", editor.current("tokens.default"))
    }
}
