@file:OptIn(SculkExperimental::class)

package studio.sculk.config

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.ExecutionContext
import studio.sculk.getOrThrow
import studio.sculk.testkit.FakeExecutor
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText

class ConfigReloadOffThreadTest {
    @TempDir
    lateinit var directory: Path

    private val file get() = directory.resolve("config.yml")

    private val executor = FakeExecutor()

    private fun load(): ConfigFile<Settings> = SculkConfig.load<Settings>(file).getOrThrow()

    @Test
    fun `the file is read off the tick thread and the listeners run back where the reload was called`() {
        val config = load()
        val listenersOnGlobal = mutableListOf<Boolean>()
        config.onChange { listenersOnGlobal += executor.owns(ExecutionContext.Global) }
        file.writeText(file.readText().replace("max-players: 100", "max-players: 7"))
        val result = executor.run { config.reloadOffThread() }
        assertEquals(7, result.getOrThrow().maxPlayers)
        assertEquals(7, config.value.maxPlayers)
        assertEquals(listOf(true), listenersOnGlobal)
        assertTrue(ExecutionContext.Async in executor.history, "the file was not read in the async context")
    }

    @Test
    fun `a rejected reload changes nothing, runs no listener and returns why`() {
        val config = load()
        var notified = 0
        config.onChange { notified++ }
        file.writeText(file.readText().replace("max-players: 100", "max-players: 900"))
        val result = executor.run { config.reloadOffThread() }
        assertTrue(result is SculkFailure, result.toString())
        assertEquals(100, config.value.maxPlayers)
        assertEquals(0, notified)
    }

    @Test
    fun `a listener's exception is rethrown after every listener ran`() {
        val config = load()
        var later = 0
        config.onChange { error("listener broke") }
        config.onChange { later++ }
        val thrown = assertThrows<IllegalStateException> { executor.run { config.reloadOffThread() } }
        assertEquals("listener broke", thrown.message)
        assertEquals(1, later)
    }
}
