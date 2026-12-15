@file:OptIn(SculkExperimental::class, ExperimentalCoroutinesApi::class)

package studio.sculk.config.admin

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.annotation.SculkExperimental
import studio.sculk.config.Range
import studio.sculk.config.SculkConfig
import studio.sculk.dialog.DialogInput
import studio.sculk.dialog.testing.FakeDialog
import studio.sculk.getOrThrow
import java.nio.file.Path

@Serializable
data class Overrides(
    val welcome: String = "Hello",
    val pvp: Boolean? = null,
    val difficulty: Difficulty? = null,
    @Range(min = 1, max = 64) val limit: Int? = null,
)

/** The dialog form over a real configuration file. */
class DialogEditorTest {
    @TempDir
    lateinit var directory: Path

    // What a client sends for an input its player left alone.
    private fun untouched(input: DialogInput): Any? = when (input) {
        is DialogInput.Text -> input.initial
        is DialogInput.Toggle -> input.initial
        is DialogInput.Choice -> input.initial ?: input.options.first().first
        is DialogInput.Number -> input.initial ?: (input.range.start + input.range.endInclusive) / 2
        is DialogInput.Amount -> null
    }

    @Test
    fun `a setting that is not set stays so when only another one is edited`() = runTest {
        val harness = EditorHarness(SculkConfig.load<Overrides>(directory.resolve("overrides.yml")).getOrThrow(), backgroundScope)
        val form = FakeDialog(DialogEditor(harness.config, { true }, harness.saves).spec("overrides.yml"), harness.player)
        val answers = form.spec.inputs.associate { it.key to untouched(it) }
        val keys = form.spec.inputs.associate { it.label to it.key }

        form.press("Save", answers + (keys.getValue("welcome") to "Welcome"))
        assertEquals(Overrides(welcome = "Welcome"), harness.config.value)

        form.press("Save", answers + mapOf(keys.getValue("pvp") to "false", keys.getValue("limit") to "8"))
        assertEquals(Overrides(pvp = false, limit = 8), harness.config.value.copy(welcome = "Hello"))
    }
}
