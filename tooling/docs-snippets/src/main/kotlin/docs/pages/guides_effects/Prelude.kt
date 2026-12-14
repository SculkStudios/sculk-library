package docs.pages.guides_effects

import docs.given.unreachable
import net.kyori.adventure.key.Key
import net.kyori.adventure.sound.Sound
import org.bukkit.Color
import org.bukkit.FireworkEffect
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.Particle
import org.bukkit.block.Block
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import studio.sculk.*
import studio.sculk.effect.*
import studio.sculk.effect.packets.positionalWaypoints
import studio.sculk.effect.testing.FakeEffects
import java.util.UUID

internal val effects: Effects get() = unreachable()
internal val ring: EmitterSpec get() = unreachable()
internal val levelUp: SoundCue get() = unreachable()
internal val altar: Location get() = unreachable()
internal val target: Location get() = unreachable()
internal val sensor: Block get() = unreachable()
internal val particle: Particle get() = unreachable()
internal val value: Any get() = unreachable()
internal val host: Player get() = unreachable()
internal val guest: Player get() = unreachable()
internal val boss: LivingEntity get() = unreachable()
internal val fighterIds: List<UUID> get() = unreachable()
internal val bounty: Player get() = unreachable()
internal val staffMember: Player get() = unreachable()
internal val teammate: Player get() = unreachable()
internal val campLocation: Location get() = unreachable()
internal val newCamp: Location get() = unreachable()

/** The plugin's own settings, whose `sounds` is a cue in config lines. */
internal class EffectSettings(var sounds: List<String>)

internal val settings: EffectSettings get() = unreachable()

/** The plugin under test: `celebrate` plays [levelUp] to the player and starts a halo over them. */
internal class CelebratingPlugin {
    fun celebrate(effects: Effects, player: Player): Unit = unreachable()
}

internal val plugin: CelebratingPlugin get() = unreachable()
