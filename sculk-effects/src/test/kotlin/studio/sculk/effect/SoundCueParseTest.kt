package studio.sculk.effect

import net.kyori.adventure.key.Key
import net.kyori.adventure.sound.Sound
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.getOrThrow
import studio.sculk.registry.RegistryNames

class SoundCueParseTest {
    private val sounds = RegistryNames.of(
        Key.key("minecraft:sound_event"),
        listOf("entity.player.levelup", "block.note_block.chime", "entity.experience_orb.pickup").map { Key.key("minecraft", it) },
    )
    private val levelUp = Key.key("minecraft:entity.player.levelup")
    private val chime = Key.key("minecraft:block.note_block.chime")

    private fun parse(vararg lines: String) = SoundCue.parse(lines.toList()) { sounds }

    @Test
    fun `a key with a volume and a pitch is one sound at tick zero`() {
        val cue = parse("entity.player.levelup 1 1.2").getOrThrow()
        assertEquals(SoundCue.of(Sound.sound(levelUp, Sound.Source.MASTER, 1f, 1.2f)), cue)
    }

    @Test
    fun `XSound's comma form and Bukkit constants read the same`() {
        assertEquals(parse("minecraft:entity.player.levelup, 0.5, 2"), parse("ENTITY_PLAYER_LEVELUP, 0.5, 2"))
        assertEquals(SoundCue.of(Sound.sound(chime, Sound.Source.MASTER, 1f, 1f)), parse("block_note_block_chime").getOrThrow())
    }

    @Test
    fun `sources and timing build a cue`() {
        val cue = parse(
            "block.note_block.chime player",
            "block.note_block.chime player 1 1.26 +4",
            "block.note_block.chime 1 1.5 @10",
        ).getOrThrow()
        assertEquals(listOf(0, 4, 10), cue.steps.map { it.tick })
        assertEquals(Sound.Source.PLAYER, cue.steps[1].sound.source())
        assertEquals(cue, parse(*cue.toLines().toTypedArray()).getOrThrow())
    }

    @Test
    fun `a range is read after a tilde and written back`() {
        val cue = parse("shop:horn 0.4 1 ~64", "block.note_block.chime").getOrThrow()
        assertEquals(listOf(64f, null), cue.steps.map { it.range })
        assertEquals(cue, parse(*cue.toLines().toTypedArray()).getOrThrow())
        assertTrue(parse("shop:horn ~0") is SculkFailure.InvalidInput)
        assertTrue(parse("shop:horn ~far") is SculkFailure.InvalidInput)
    }

    @Test
    fun `resource-pack sounds pass through, misspelt vanilla ones suggest the real name`() {
        assertEquals(Key.key("shop:jingle"), parse("shop:jingle").getOrThrow().steps.single().sound.name())
        val typo = parse("entity.player.levelupp") as SculkFailure
        assertTrue(typo.describe().contains("entity.player.levelup"), typo.describe())
    }

    @Test
    fun `malformed numbers and nothing at all are refused`() {
        assertTrue(parse("entity.player.levelup loud") is SculkFailure.InvalidInput)
        assertTrue(parse("entity.player.levelup 1 0") is SculkFailure.InvalidInput)
        assertTrue(parse("entity.player.levelup 1 1 1") is SculkFailure.InvalidInput)
        assertTrue(parse(" ") is SculkFailure.InvalidInput)
    }
}
