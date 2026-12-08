package studio.sculk.world

import com.destroystokyo.paper.profile.ProfileProperty
import io.papermc.paper.registry.RegistryAccess
import io.papermc.paper.registry.RegistryKey
import net.kyori.adventure.key.Key
import net.kyori.adventure.text.Component
import org.bukkit.Bukkit
import org.bukkit.DyeColor
import org.bukkit.NamespacedKey
import org.bukkit.block.BlockState
import org.bukkit.block.Container
import org.bukkit.block.CreatureSpawner
import org.bukkit.block.Sign
import org.bukkit.block.Skull
import org.bukkit.block.sign.Side
import org.bukkit.inventory.ItemStack
import studio.sculk.annotation.SculkExperimental
import java.util.UUID

/**
 * What a block entity holds, written in the same batch step as its block by [BlockEdits.Builder.set]:
 * on the region that owns the chunk, right after the block, so no viewer sees the block without it.
 * Immutable; items are copied when it is made.
 */
@SculkExperimental
public sealed class BlockEntityEdit {
    /** What the block must be, for error messages. */
    internal abstract val needs: String

    /** Whether [state] is the block entity this edits. */
    internal abstract fun fits(state: BlockState): Boolean

    /** Writes this onto [state], a snapshot that [fits]; the caller updates the world with it. */
    internal abstract fun write(state: BlockState)

    /** What this names that the running server lacks, or null; needs a running server. */
    internal open fun unresolved(): String? = null

    /**
     * Sign text: up to four lines per side, rendered components (values already placed by the caller),
     * [glowing] text, [color] of the text, and [waxed] so players cannot edit it.
     */
    @SculkExperimental
    public class SignText(
        front: List<Component>,
        back: List<Component> = emptyList(),
        public val glowing: Boolean = false,
        public val color: DyeColor = DyeColor.BLACK,
        public val waxed: Boolean = true,
    ) : BlockEntityEdit() {
        public val front: List<Component> = front.toList()
        public val back: List<Component> = back.toList()

        init {
            require(this.front.size <= LINES && this.back.size <= LINES) { "a sign side has at most $LINES lines" }
        }

        override val needs: String get() = "a sign"

        override fun fits(state: BlockState): Boolean = state is Sign

        override fun write(state: BlockState) {
            val sign = state as Sign
            listOf(Side.FRONT to front, Side.BACK to back).forEach { (side, lines) ->
                val face = sign.getSide(side)
                for (line in 0 until LINES) face.line(line, lines.getOrElse(line) { Component.empty() })
                face.isGlowingText = glowing
                face.color = color
            }
            sign.isWaxed = waxed
        }

        override fun toString(): String = "SignText(${front.size} front, ${back.size} back, glowing=$glowing, waxed=$waxed)"

        private companion object {
            const val LINES = 4
        }
    }

    /**
     * A player head's profile: [textures], the base64 `textures` property a skin service gives, shown
     * without a lookup; [id] and [name] identify it, or a random id is used.
     */
    @SculkExperimental
    public class SkullProfile(public val textures: String, public val id: UUID? = null, public val name: String? = null) :
        BlockEntityEdit() {
        init {
            require(textures.isNotBlank()) { "a skull's textures are not blank" }
        }

        override val needs: String get() = "a player head"

        override fun fits(state: BlockState): Boolean = state is Skull

        override fun write(state: BlockState) {
            val profile = Bukkit.createProfile(id ?: UUID.nameUUIDFromBytes(textures.toByteArray()), name)
            profile.setProperty(ProfileProperty("textures", textures))
            (state as Skull).setPlayerProfile(profile)
        }

        override fun toString(): String = "SkullProfile(${name ?: id ?: "textures"})"
    }

    /**
     * A monster spawner of [entity], such as `minecraft:zombie`, waiting between [minDelay] and
     * [maxDelay] ticks, spawning [count] at a time while a player is within [playerRange] blocks.
     */
    @SculkExperimental
    public class Spawner(
        public val entity: Key,
        public val minDelay: Int = 200,
        public val maxDelay: Int = 800,
        public val count: Int = 4,
        public val playerRange: Int = 16,
    ) : BlockEntityEdit() {
        init {
            require(minDelay in 0..maxDelay) { "a spawner's delays run from zero up, minimum first, not $minDelay..$maxDelay" }
            require(count > 0 && playerRange > 0) {
                "a spawner spawns at least one, within at least a block, not $count within $playerRange"
            }
        }

        override val needs: String get() = "a monster spawner"

        override fun fits(state: BlockState): Boolean = state is CreatureSpawner

        private fun type() =
            RegistryAccess.registryAccess().getRegistry(RegistryKey.ENTITY_TYPE).get(NamespacedKey(entity.namespace(), entity.value()))

        override fun unresolved(): String? = if (type() == null) "entity type ${entity.asString()}" else null

        override fun write(state: BlockState) {
            val spawner = state as CreatureSpawner
            spawner.spawnedType = requireNotNull(type()) { "this server has no entity type ${entity.asString()}" }
            // Paper refuses a minimum above the current maximum, so the order depends on the direction.
            if (minDelay > spawner.maxSpawnDelay) {
                spawner.maxSpawnDelay = maxDelay
                spawner.minSpawnDelay = minDelay
            } else {
                spawner.minSpawnDelay = minDelay
                spawner.maxSpawnDelay = maxDelay
            }
            spawner.spawnCount = count
            spawner.requiredPlayerRange = playerRange
        }

        override fun toString(): String = "Spawner(${entity.asString()}, $minDelay..$maxDelay)"
    }

    /** A container's contents by slot, replacing what it held, and its [name] when not null. */
    @SculkExperimental
    public class Contents(items: Map<Int, ItemStack>, public val name: Component? = null) : BlockEntityEdit() {
        private val copies: Map<Int, ItemStack> = items.mapValues { (_, item) -> item.clone() }

        /** Copies of the items by slot; changing them changes nothing. */
        public val items: Map<Int, ItemStack> get() = copies.mapValues { (_, item) -> item.clone() }

        init {
            require(copies.keys.all { it >= 0 }) { "a slot is zero or more" }
        }

        override val needs: String get() = "a container"

        override fun fits(state: BlockState): Boolean = state is Container && copies.keys.all { it < state.snapshotInventory.size }

        override fun write(state: BlockState) {
            val container = state as Container
            val inventory = container.snapshotInventory
            inventory.clear()
            copies.forEach { (slot, item) -> inventory.setItem(slot, item.clone()) }
            name?.let(container::customName)
        }

        override fun toString(): String = "Contents(${copies.size} stacks${name?.let { ", named" }.orEmpty()})"
    }
}
