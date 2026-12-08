package docs.pages.guides_entities

import com.destroystokyo.paper.entity.ai.GoalType
import docs.given.unreachable
import net.kyori.adventure.key.Key
import net.kyori.adventure.text.Component
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.attribute.AttributeModifier
import org.bukkit.block.Block
import org.bukkit.entity.Cat
import org.bukkit.entity.Horse
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Parrot
import org.bukkit.entity.Player
import org.bukkit.entity.Pose
import org.bukkit.entity.Wolf
import org.bukkit.entity.Zombie
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.plugin.Plugin
import studio.sculk.*
import studio.sculk.annotation.SculkExperimental
import studio.sculk.entity.*
import studio.sculk.item.item
import studio.sculk.paper.EntityMeta
import studio.sculk.paper.withEntity
import studio.sculk.state.MetaKey
import studio.sculk.text.send
import kotlin.time.Duration.Companion.seconds

internal val plugin: Plugin get() = unreachable()
internal val entities: Entities get() = unreachable()
internal val gatePost: Location get() = unreachable()
internal val zombie: Zombie get() = unreachable()
internal val horse: Horse get() = unreachable()
internal val parrot: Parrot get() = unreachable()
internal val cat: Cat get() = unreachable()
internal val wolf: Wolf get() = unreachable()
internal val bench: Block get() = unreachable()
internal val target: LivingEntity get() = unreachable()
internal val attacker: Player get() = unreachable()
internal val guardPlayer: MobGoal<Zombie> get() = unreachable()

/** Something of the plugin's own with a lifetime: a minigame round, an arena. */
internal class Round(val scope: ResourceScope)

internal val event: Round get() = unreachable()
internal val arena: Round get() = unreachable()

/** The plugin's own rideable, steered by the keys a seated player holds. */
internal class Cart(val location: Location, var speed: Double, var turn: Float)

internal val cart: Cart get() = unreachable()
