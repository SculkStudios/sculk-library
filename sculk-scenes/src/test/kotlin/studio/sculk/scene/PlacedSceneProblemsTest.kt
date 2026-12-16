package studio.sculk.scene

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.SculkFailure
import studio.sculk.config.ConfigFile
import studio.sculk.config.SculkConfig
import studio.sculk.getOrThrow
import studio.sculk.scene.testing.FakeScene
import studio.sculk.scene.testing.FakeScenes
import studio.sculk.testkit.RecordingLog
import java.nio.file.Path

/** Why a placed scene is not there reaches the plugin's log, unless the plugin asked to hear it itself. */
class PlacedSceneProblemsTest {
    @TempDir
    lateinit var folder: Path

    private val server = SceneServer()
    private val scope get() = server.runtime.scope

    @AfterEach
    fun close() = server.close()

    private fun file(vararg places: ScenePlace): ConfigFile<PlacedScenesFile> =
        SculkConfig.load(folder.resolve("holograms.yml"), PlacedScenesFile.serializer()).getOrThrow()
            .also { it.save(PlacedScenesFile(places.toList())) }

    private fun warnings(): List<String> = server.runtime.logged.entries.filter { it.level == RecordingLog.Level.WARN }.map { it.message }

    private fun showAll(holograms: PlacedScenes) = server.runtime.executor.run { holograms.showAll() }

    @Test
    fun `a place whose world is not loaded is one warning with the remedy each time the scenes are shown`() {
        val holograms = server.scenes.placed(file(ScenePlace("daily", "event_world")), scope) { scene { text("title", "Daily") } }
        showAll(holograms)
        assertTrue(warnings().single().contains("event_world") && warnings().single().contains("once the world is loaded"), "${warnings()}")
        showAll(holograms)
        assertEquals(2, warnings().size)
    }

    @Test
    fun `a spec refused on every refresh is logged once until the scenes are shown again`() {
        // Without ViewerTexts, per-viewer text for everyone is refused.
        var perViewer = false
        val holograms = FakeScenes().placed(file(ScenePlace("daily", "world")), scope) {
            scene { text("title", "Daily", perViewer = perViewer) }
        }
        showAll(holograms)
        (holograms.shown.getValue("daily") as FakeScene).markSpawned(true)
        perViewer = true
        repeat(3) { holograms.refresh() }
        assertEquals(1, warnings().size, "${warnings()}")
        showAll(holograms)
        assertEquals(2, warnings().size, "${warnings()}")
    }

    @Test
    fun `a plugin that takes problems itself finds none in its log`() {
        val heard = mutableListOf<SculkFailure>()
        val places = file(ScenePlace("daily", "event_world"))
        val holograms =
            server.scenes.placed(places, scope, onProblem = { _, failure -> heard += failure }) { scene { text("title", "Daily") } }
        showAll(holograms)
        assertEquals(1, heard.size)
        assertEquals(emptyList<String>(), warnings())
    }
}
