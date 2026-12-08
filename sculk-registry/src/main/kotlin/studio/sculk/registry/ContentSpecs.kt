package studio.sculk.registry

import net.kyori.adventure.key.Key
import net.kyori.adventure.text.Component
import org.bukkit.damage.DamageEffect
import org.bukkit.damage.DamageScaling
import org.bukkit.damage.DeathMessageType
import org.bukkit.inventory.EquipmentSlotGroup
import studio.sculk.annotation.SculkExperimental

/**
 * Entries of one registry chosen as Paper's `RegistryKeySet` holds them: one tag, or a list of
 * entries. A tag of the registry being added to is created empty when no datapack defines it; a tag
 * of another registry (the item tag of an enchantment's supported items) must exist on the server,
 * and a missing one, like a listed entry that does not exist, stops the server while it loads, as it
 * would in a datapack. Vanilla renames tags between versions (`minecraft:enchantable/sword` is gone
 * in 26.3), so prefer tags present on every version the plugin supports, or a tag of its own.
 */
@SculkExperimental
public sealed class EntryKeys {
    /** Every entry of the tag [key], such as `minecraft:swords`. */
    @SculkExperimental
    public class Tag internal constructor(public val key: Key) : EntryKeys() {
        override fun equals(other: Any?): Boolean = other is Tag && other.key == key

        override fun hashCode(): Int = key.hashCode()

        override fun toString(): String = "#${key.asString()}"
    }

    /** Exactly [keys], at least one. */
    @SculkExperimental
    public class Entries internal constructor(keys: Set<Key>) : EntryKeys() {
        public val keys: Set<Key> = keys.toSet()

        override fun equals(other: Any?): Boolean = other is Entries && other.keys == keys

        override fun hashCode(): Int = keys.hashCode()

        override fun toString(): String = keys.joinToString(prefix = "[", postfix = "]") { it.asString() }
    }

    @SculkExperimental
    public companion object {
        /** Every entry of the tag [key]. */
        public fun tag(key: Key): EntryKeys = Tag(key)

        /** Exactly [keys]; throws [IllegalArgumentException] when none is given. */
        public fun of(vararg keys: Key): EntryKeys {
            require(keys.isNotEmpty()) { "name at least one entry, or use a tag" }
            return Entries(keys.toSet())
        }
    }
}

/** An enchanting cost: [base] at level 1, plus [perLevel] for each level above it. */
@SculkExperimental
public class EnchantmentCost(public val base: Int, public val perLevel: Int) {
    init {
        require(base >= 0 && perLevel >= 0) { "an enchanting cost is not negative, was $base + $perLevel per level" }
    }

    override fun equals(other: Any?): Boolean = other is EnchantmentCost && other.base == base && other.perLevel == perLevel

    override fun hashCode(): Int = 31 * base + perLevel

    override fun toString(): String = "$base + $perLevel per level"
}

/**
 * A custom enchantment, registered with [registerEnchantment]. [supportedItems] can carry it (an
 * anvil and `/enchant` accept it on them), [primaryItems] get it from an enchanting table, by
 * default the supported items. [slots] are where the item must be for it to count; it conflicts with
 * every enchantment in [exclusiveWith].
 *
 * Paper registers an enchantment's data, not its effects: what it does is the plugin's own code,
 * reading the level from the item (`ItemStack.getEnchantmentLevel`) in the events it cares about.
 */
@SculkExperimental
public class EnchantmentSpec(
    public val description: Component,
    public val supportedItems: EntryKeys,
    slots: Set<EquipmentSlotGroup>,
    public val maxLevel: Int = 1,
    public val weight: Int = 1,
    public val minimumCost: EnchantmentCost = EnchantmentCost(1, 10),
    public val maximumCost: EnchantmentCost = EnchantmentCost(51, 10),
    public val anvilCost: Int = 1,
    public val primaryItems: EntryKeys? = null,
    public val exclusiveWith: EntryKeys? = null,
) {
    public val slots: Set<EquipmentSlotGroup> = slots.toSet()

    init {
        require(maxLevel in 1..MAX_LEVEL) { "an enchantment's maximum level is 1 to $MAX_LEVEL, was $maxLevel" }
        require(weight in 1..MAX_WEIGHT) { "an enchantment's weight is 1 to $MAX_WEIGHT, was $weight" }
        require(anvilCost >= 0) { "an anvil cost is not negative, was $anvilCost" }
        require(slots.isNotEmpty()) { "an enchantment is active in at least one slot group" }
    }

    @SculkExperimental
    public companion object {
        /** Minecraft's highest enchantment level. */
        public const val MAX_LEVEL: Int = 255

        /** Minecraft's highest enchantment weight. */
        public const val MAX_WEIGHT: Int = 1024
    }
}

/**
 * A custom damage type, registered with [registerDamageType]. A death by it shows the translation
 * `death.attack.<messageId>` (`.player` when a player caused it, `.item` with a named weapon), which
 * no client knows: ship it in a resource pack or as a server-side translation (Adventure's
 * `GlobalTranslator`, which `sculk-text` translations use). [effect] and [deathMessage] are vanilla's
 * defaults when null.
 */
@SculkExperimental
public class DamageTypeSpec(
    public val messageId: String,
    public val exhaustion: Float = 0.1f,
    public val scaling: DamageScaling = DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER,
    public val effect: DamageEffect? = null,
    public val deathMessage: DeathMessageType? = null,
) {
    init {
        require(MESSAGE_ID.matches(messageId)) { "a message id is lower-case letters, digits, '_', '-' and '.', was '$messageId'" }
        require(exhaustion >= 0f) { "exhaustion is not negative, was $exhaustion" }
    }

    private companion object {
        val MESSAGE_ID = Regex("[a-z0-9_.-]+")
    }
}

/** The sound a jukebox song or an instrument plays: one the server knows, or one a resource pack adds. */
@SculkExperimental
public sealed class SoundEventRef {
    /** The sound event [key] of the server's sound registry, such as `minecraft:music_disc.cat`. */
    @SculkExperimental
    public class Registered internal constructor(public val key: Key) : SoundEventRef() {
        override fun equals(other: Any?): Boolean = other is Registered && other.key == key

        override fun hashCode(): Int = key.hashCode()

        override fun toString(): String = key.asString()
    }

    /**
     * The sound [location] of the client's resource pack, heard [fixedRange] blocks away, or at a
     * distance that grows with its volume when null.
     */
    @SculkExperimental
    public class Custom internal constructor(public val location: Key, public val fixedRange: Float?) : SoundEventRef() {
        init {
            fixedRange?.let { require(it > 0f) { "a sound's range is positive, was $it" } }
        }

        override fun equals(other: Any?): Boolean = other is Custom && other.location == location && other.fixedRange == fixedRange

        override fun hashCode(): Int = 31 * location.hashCode() + fixedRange.hashCode()

        override fun toString(): String = "${location.asString()} (custom)"
    }

    @SculkExperimental
    public companion object {
        /** A sound event the server registers; see [Registered]. */
        public fun registered(key: Key): SoundEventRef = Registered(key)

        /** A sound a resource pack provides; see [Custom]. */
        public fun custom(location: Key, fixedRange: Float? = null): SoundEventRef = Custom(location, fixedRange)
    }
}

/**
 * A music disc's song, registered with [registerJukeboxSong]; an item plays it through its
 * `jukebox_playable` component. [lengthSeconds] is how long the jukebox counts it as playing and
 * [comparatorOutput] the signal a comparator reads meanwhile.
 */
@SculkExperimental
public class JukeboxSongSpec(
    public val sound: SoundEventRef,
    public val description: Component,
    public val lengthSeconds: Float,
    public val comparatorOutput: Int = 0,
) {
    init {
        require(lengthSeconds > 0f) { "a song lasts a positive number of seconds, was $lengthSeconds" }
        require(comparatorOutput in 0..15) { "a comparator reads 0 to 15, was $comparatorOutput" }
    }
}

/**
 * A goat horn's sound, registered with [registerInstrument]; an item plays it through its
 * `instrument` component. Using the horn plays [sound] for [durationSeconds], the cooldown too,
 * heard [range] blocks away. [durabilityDamage] is what each use costs a damageable horn; servers
 * before 26.3 have no such field and refuse a value other than null.
 */
@SculkExperimental
public class InstrumentSpec(
    public val sound: SoundEventRef,
    public val description: Component,
    public val durationSeconds: Float,
    public val range: Float,
    public val durabilityDamage: Int? = null,
) {
    init {
        require(durationSeconds > 0f) { "an instrument plays for a positive number of seconds, was $durationSeconds" }
        require(range > 0f) { "an instrument's range is positive, was $range" }
        durabilityDamage?.let { require(it >= 0) { "durability damage is not negative, was $it" } }
    }
}

/**
 * An armour trim material, registered with [registerTrimMaterial] (Paper 26.2 and later). [palette]
 * names the colour palette the client's resource pack defines for it; Paper 26.2 takes only its value,
 * the palette's file name, without a namespace.
 */
@SculkExperimental
public class TrimMaterialSpec(public val palette: Key, public val description: Component)

/**
 * An armour trim pattern, registered with [registerTrimPattern] (Paper 26.2 and later). [assetId]
 * names the trim textures in the client's resource pack; a [decal] is drawn over the armour's own
 * colour rather than tinted.
 */
@SculkExperimental
public class TrimPatternSpec(public val assetId: Key, public val description: Component, public val decal: Boolean = false)

/**
 * A banner pattern, registered with [registerBannerPattern]: [assetId] names its texture in the
 * client's resource pack and [translationKey] the base of its name, which gets the colour appended.
 */
@SculkExperimental
public class BannerPatternSpec(public val assetId: Key, public val translationKey: String) {
    init {
        require(translationKey.isNotBlank()) { "a banner pattern names a translation key" }
    }
}

/**
 * A painting, registered with [registerPaintingVariant]: [assetId] names its texture in the
 * client's resource pack, [width] and [height] its size in blocks, 1 to 16. Placing a painting
 * picks among the variants of the `minecraft:placeable` tag only; add this one with [registerTags].
 */
@SculkExperimental
public class PaintingVariantSpec(
    public val assetId: Key,
    public val width: Int,
    public val height: Int,
    public val title: Component? = null,
    public val author: Component? = null,
) {
    init {
        require(width in 1..16 && height in 1..16) { "a painting is 1 to 16 blocks each way, was $width x $height" }
    }
}
