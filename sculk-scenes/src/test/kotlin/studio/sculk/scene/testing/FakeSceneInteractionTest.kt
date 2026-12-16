package studio.sculk.scene.testing

import net.kyori.adventure.identity.Identity
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Location
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.effect.Track
import studio.sculk.execution.SculkScope
import studio.sculk.getOrThrow
import studio.sculk.placeholder.PlaceholderRegistry
import studio.sculk.placeholder.Refresh
import studio.sculk.scene.Anchor
import studio.sculk.scene.Fixtures
import studio.sculk.scene.SceneClick
import studio.sculk.scene.Transform
import studio.sculk.scene.Visibility
import studio.sculk.scene.scene
import studio.sculk.testkit.FakeExecutor

/** Clicks, animations and per-viewer text for everyone, as the fake models them. */
class FakeSceneInteractionTest {
    private val scope = SculkScope.root("plugin", FakeExecutor()) {}
    private val placeholders = PlaceholderRegistry(scope)
    private val alex = Fixtures.player("Alex")
    private val sam = Fixtures.player("Sam")
    private val anchor = Anchor.At(Location(null, 0.0, 64.0, 0.0))
    private val kiosk = scene {
        text("label", "Hello <shop_name>", perViewer = true)
        interaction("button", width = 1.5f)
    }

    init {
        placeholders.audience("shop:name", Refresh.Live) { audience.getOrDefault(Identity.NAME, null) }
    }

    @Test
    fun `with a ViewerTexts per-viewer text for everyone renders for whoever looks`() {
        val scene = FakeScenes(
            placeholders,
            perViewerForEveryone = true,
        ).spawn(kiosk, anchor, Visibility.Everyone).getOrThrow() as FakeScene
        val plain = PlainTextComponentSerializer.plainText()
        assertEquals("Hello Alex", plain.serialize(scene.textOf("label", alex)))
        assertEquals("Hello Sam", plain.serialize(scene.textOf("label", sam)))
    }

    @Test
    fun `a click reaches the handler of its interaction node, and only an interaction node takes one`() {
        val scene = FakeScenes(placeholders, perViewerForEveryone = true).spawn(kiosk, anchor).getOrThrow() as FakeScene
        val clicks = mutableListOf<String>()
        scene.onClick("button") { clicks += "${it.player.name} ${it.action}" }
        assertTrue(scene.click(SceneClick(scene, "button", alex, SceneClick.Action.ATTACK, null)))
        assertEquals(listOf("Alex ATTACK"), clicks)
        assertThrows<IllegalArgumentException> { scene.onClick("label") {} }
        assertFalse(scene.click(SceneClick(scene, "other", alex, SceneClick.Action.INTERACT, null)))
    }

    @Test
    fun `a click of a player the scene is hidden from runs nothing`() {
        val scene = FakeScenes(placeholders, perViewerForEveryone = true).spawn(kiosk, anchor).getOrThrow() as FakeScene
        var clicks = 0
        scene.onClick("button") { clicks++ }
        val click = SceneClick(scene, "button", alex, SceneClick.Action.ATTACK, null)
        scene.hide(alex)
        assertFalse(scene.click(click))
        assertEquals(0, clicks)
        scene.show(alex)
        assertTrue(scene.click(click))
        assertEquals(1, clicks)
    }

    @Test
    fun `a new animation of a node replaces the old one and closing the scene ends them all`() {
        val scene = FakeScenes(placeholders, perViewerForEveryone = true).spawn(kiosk, anchor).getOrThrow() as FakeScene
        val first = scene.animate("label", Track.constant(Transform.IDENTITY))
        val second = scene.animate("label", Track.constant(Transform.IDENTITY.scaled(2f)))
        assertFalse(first.isRunning)
        assertTrue(second.isRunning)
        assertThrows<IllegalArgumentException> { scene.animate("button", Track.constant(Transform.IDENTITY)) }
        scene.close()
        assertFalse(second.isRunning)
        assertEquals(listOf(first, second), scene.animations)
    }
}
