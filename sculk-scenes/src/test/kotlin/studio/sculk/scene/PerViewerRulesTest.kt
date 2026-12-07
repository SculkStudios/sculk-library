package studio.sculk.scene

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import studio.sculk.SculkResult
import studio.sculk.placeholder.PlaceholderChange
import studio.sculk.placeholder.PlaceholderKey
import java.util.UUID

/** Per-viewer text for everyone, drawn on one shared entity by a ViewerTexts. */
class PerViewerRulesTest {
    private val alex = UUID.nameUUIDFromBytes("alex".toByteArray())
    private val sam = UUID.nameUUIDFromBytes("sam".toByteArray())
    private val target = UUID.nameUUIDFromBytes("target".toByteArray())
    private val key = PlaceholderKey.parse("shop:coins")
    private val greeting = scene {
        text("title", "Welcome")
        text("hello", "Hello <player_name>", perViewer = true)
    }

    @Test
    fun `per-viewer text for everyone is accepted when a ViewerTexts draws it`() {
        assertEquals(SculkResult.ok(), SceneRules.check(greeting, Viewers.of(Visibility.Everyone), viewerTexts = true))
    }

    @Test
    fun `per-viewer text for everyone is one shared entity, however many players are online`() {
        val slots = SceneRules.slots(greeting, Viewers.of(Visibility.Everyone).hide(alex)) { true }
        assertEquals(listOf(SlotKey("title", null), SlotKey("hello", null)), slots)
    }

    @Test
    fun `a change redraws the shared per-viewer text only for the viewers whose render it alters`() {
        val viewers = setOf(alex, sam)
        assertEquals(viewers, SceneRules.affected(PlaceholderChange.Everyone(key), viewers, null))
        assertEquals(setOf(alex), SceneRules.affected(PlaceholderChange.Audience(key, alex), viewers, null))
        assertEquals(emptySet<UUID>(), SceneRules.affected(PlaceholderChange.Audience(key, target), viewers, null))
        assertEquals(
            viewers,
            SceneRules.affected(PlaceholderChange.Audience(key, target), viewers, target),
            "the target renders into every text",
        )
        assertEquals(setOf(sam), SceneRules.affected(PlaceholderChange.Relation(key, sam, target), viewers, target))
        assertEquals(emptySet<UUID>(), SceneRules.affected(PlaceholderChange.Relation(key, sam, alex), viewers, target))
    }

    @Test
    fun `an interaction node redraws its box or moves, and never needs a replacement`() {
        val small = InteractionNode("button", 1f, 1f)
        assertEquals(setOf(Part.HITBOX), SceneDiff.parts(small, small.copy(width = 2f)))
        assertEquals(setOf(Part.HITBOX), SceneDiff.parts(small, small.copy(responsive = true)))
        assertEquals(setOf(Part.TRANSFORM), SceneDiff.parts(small, small.copy(offset = Vec3(0f, 1f, 0f))))
        assertEquals(null, SceneDiff.parts(small, TextNode("button", "Click")))
    }

    @Test
    fun `an interaction keeps only the translation of a transform`() {
        val moved = scene { interaction("button", offset = Vec3(1f, 0f, 0f)) }
            .withTransform("button", Transform(translation = Vec3(0f, 2f, 0f), scale = Vec3.of(3f)))
        assertEquals(InteractionNode("button", offset = Vec3(0f, 2f, 0f)), moved.node("button"))
    }
}
