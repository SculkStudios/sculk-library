package studio.sculk.item

import net.kyori.adventure.key.Key
import org.bukkit.attribute.AttributeModifier
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.EquipmentSlotGroup
import studio.sculk.annotation.SculkExperimental

/**
 * Registry entries named either by one tag ([tag]) or by their keys ([keys]), never both: blocks
 * for a [Tool.Rule], items for [ItemSpecBuilder.repairable]. [ItemSpec.check] confirms the server
 * has registered the tag or every key.
 */
@SculkExperimental
public class KeySet private constructor(
    /** The tag, such as `minecraft:mineable/pickaxe`, or null when [keys] lists the entries. */
    public val tag: Key?,
    keys: Set<Key>,
) {
    /** The entries, empty when [tag] names them. */
    public val keys: Set<Key> = keys.toSet()

    override fun equals(other: Any?): Boolean = other is KeySet && other.tag == tag && other.keys == keys

    override fun hashCode(): Int = 31 * tag.hashCode() + keys.hashCode()

    override fun toString(): String = tag?.let { "KeySet(#${it.asString()})" } ?: "KeySet($keys)"

    @SculkExperimental
    public companion object {
        /** Every entry of the tag [tag]. */
        public fun tag(tag: Key): KeySet = KeySet(tag, emptySet())

        /** The entries [keys], at least one. */
        public fun of(keys: Set<Key>): KeySet {
            require(keys.isNotEmpty()) { "a key set names at least one entry" }
            return KeySet(null, keys)
        }

        /** The entries [keys], at least one. */
        public fun of(vararg keys: Key): KeySet = of(keys.toSet())
    }
}

/**
 * Lets the item be worn in [slot] (`minecraft:equippable`), shown with the equipment model
 * [assetId]. Pointing [assetId] at a vanilla model, such as [DIAMOND], dresses any item as that
 * armour with no resource pack. Asset ids and camera overlays are resource pack paths, not registry
 * entries, so nothing checks them; [allowedEntities] are checked by [ItemSpec.check].
 *
 * [equipOnInteract], [canBeSheared] and [shearSound] need Paper 1.21.11 or later: an older server
 * reports a spec that sets them away from their defaults as unsupported.
 */
@SculkExperimental
public class Equippable(
    public val slot: EquipmentSlot,
    /** The sound event played when it is put on; null for the generic armour sound. */
    public val equipSound: Key? = null,
    /** The equipment model (`asset_id`), `assets/<namespace>/equipment/<path>.json`; null shows none. */
    public val assetId: Key? = null,
    /** A texture drawn over the screen while it is worn, as a carved pumpkin's is; null for none. */
    public val cameraOverlay: Key? = null,
    allowedEntities: Set<Key>? = null,
    /** Whether a dispenser puts it on an entity in front of it. */
    public val dispensable: Boolean = true,
    /** Whether using it from the hand swaps it with what is worn. */
    public val swappable: Boolean = true,
    /** Whether it loses durability when the wearer is hurt. */
    public val damageOnHurt: Boolean = true,
    /** Whether using it on an entity puts it on that entity. */
    public val equipOnInteract: Boolean = false,
    /** Whether shears take it off an entity wearing it. */
    public val canBeSheared: Boolean = false,
    /** The sound event played when it is sheared off; null for the default. */
    public val shearSound: Key? = null,
) {
    /** The entity types, by key, that may wear it; null for any. */
    public val allowedEntities: Set<Key>? = allowedEntities?.toSet()

    /** Whether this sets a field that needs Paper 1.21.11 or later. */
    internal val usesNewerFields: Boolean get() = equipOnInteract || canBeSheared || shearSound != null

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        return other is Equippable &&
            other.slot == slot &&
            other.equipSound == equipSound &&
            other.assetId == assetId &&
            other.cameraOverlay == cameraOverlay &&
            other.allowedEntities == allowedEntities &&
            other.dispensable == dispensable &&
            other.swappable == swappable &&
            other.damageOnHurt == damageOnHurt &&
            other.equipOnInteract == equipOnInteract &&
            other.canBeSheared == canBeSheared &&
            other.shearSound == shearSound
    }

    override fun hashCode(): Int = listOf(
        slot,
        equipSound,
        assetId,
        cameraOverlay,
        allowedEntities,
        dispensable,
        swappable,
        damageOnHurt,
        equipOnInteract,
        canBeSheared,
        shearSound,
    ).hashCode()

    override fun toString(): String = "Equippable(slot=$slot, equipSound=$equipSound, assetId=$assetId, cameraOverlay=$cameraOverlay, " +
        "allowedEntities=$allowedEntities, dispensable=$dispensable, swappable=$swappable, damageOnHurt=$damageOnHurt, " +
        "equipOnInteract=$equipOnInteract, canBeSheared=$canBeSheared, shearSound=$shearSound)"

    /** Vanilla equipment models and overlays, usable as [assetId] and [cameraOverlay] with no resource pack. */
    @SculkExperimental
    public companion object {
        public val LEATHER: Key = Key.key("minecraft:leather")
        public val CHAINMAIL: Key = Key.key("minecraft:chainmail")
        public val IRON: Key = Key.key("minecraft:iron")
        public val GOLD: Key = Key.key("minecraft:gold")
        public val DIAMOND: Key = Key.key("minecraft:diamond")
        public val NETHERITE: Key = Key.key("minecraft:netherite")
        public val TURTLE_SCUTE: Key = Key.key("minecraft:turtle_scute")
        public val ELYTRA: Key = Key.key("minecraft:elytra")

        /** The carved pumpkin's view. */
        public val PUMPKIN_OVERLAY: Key = Key.key("minecraft:misc/pumpkinblur")
    }
}

/**
 * Makes the item a mining tool (`minecraft:tool`): the first of [rules] that matches a block decides
 * its mining speed and whether it drops; other blocks mine at [defaultMiningSpeed].
 * [canDestroyBlocksInCreative] false needs Paper 1.21.11 or later.
 */
@SculkExperimental
public class Tool(
    rules: List<Rule> = emptyList(),
    /** The mining speed where no rule sets one, finite and 0 or more; 1 is a bare hand. */
    public val defaultMiningSpeed: Float = 1f,
    /** Durability each mined block costs, 0 or more. */
    public val damagePerBlock: Int = 1,
    /** Whether a creative player holding it breaks blocks; false stops it, as a sword does. */
    public val canDestroyBlocksInCreative: Boolean = true,
) {
    public val rules: List<Rule> = rules.toList()

    init {
        require(defaultMiningSpeed.isFinite() && defaultMiningSpeed >= 0f) {
            "defaultMiningSpeed must be 0 or more, was $defaultMiningSpeed"
        }
        require(damagePerBlock >= 0) { "damagePerBlock must not be negative, was $damagePerBlock" }
    }

    /** For [blocks]: the mining [speed] (null leaves it), and whether they drop ([correctForDrops], null leaves it). */
    @SculkExperimental
    public class Rule(
        public val blocks: KeySet,
        /** Above 0. */
        public val speed: Float? = null,
        public val correctForDrops: Boolean? = null,
    ) {
        init {
            speed?.let { require(it.isFinite() && it > 0f) { "a rule's speed must be above 0, was $it" } }
        }

        override fun equals(other: Any?): Boolean =
            other is Rule && other.blocks == blocks && sameFloat(other.speed, speed) && other.correctForDrops == correctForDrops

        override fun hashCode(): Int = listOf(blocks, speed, correctForDrops).hashCode()

        override fun toString(): String = "Rule(blocks=$blocks, speed=$speed, correctForDrops=$correctForDrops)"
    }

    override fun equals(other: Any?): Boolean = other is Tool &&
        other.rules == rules &&
        sameFloat(other.defaultMiningSpeed, defaultMiningSpeed) &&
        other.damagePerBlock == damagePerBlock &&
        other.canDestroyBlocksInCreative == canDestroyBlocksInCreative

    override fun hashCode(): Int = listOf(rules, defaultMiningSpeed, damagePerBlock, canDestroyBlocksInCreative).hashCode()

    override fun toString(): String = "Tool(rules=$rules, defaultMiningSpeed=$defaultMiningSpeed, damagePerBlock=$damagePerBlock, " +
        "canDestroyBlocksInCreative=$canDestroyBlocksInCreative)"
}

/**
 * One attribute modifier the item gives while in [slot] (`minecraft:attribute_modifiers`): [amount]
 * of [attribute] by [operation]. [id] tells modifiers apart: two of one attribute need different ids.
 */
@SculkExperimental
public class ItemAttribute(
    /** The attribute, such as `minecraft:attack_damage`; [ItemSpec.check] confirms it is registered. */
    public val attribute: Key,
    /** Finite. */
    public val amount: Double,
    public val operation: AttributeModifier.Operation = AttributeModifier.Operation.ADD_NUMBER,
    public val slot: EquipmentSlotGroup = EquipmentSlotGroup.ANY,
    public val id: Key = defaultId(attribute, slot),
) {
    init {
        require(amount.isFinite()) { "amount must be finite, was $amount" }
    }

    override fun equals(other: Any?): Boolean = other is ItemAttribute &&
        other.attribute == attribute &&
        other.amount.toBits() == amount.toBits() &&
        other.operation == operation &&
        other.slot == slot &&
        other.id == id

    override fun hashCode(): Int = listOf(attribute, amount, operation, slot.toString(), id).hashCode()

    override fun toString(): String = "ItemAttribute(attribute=$attribute, amount=$amount, operation=$operation, slot=$slot, id=$id)"

    private companion object {
        // Stable across restarts, so a modifier written by an older build is the same modifier.
        fun defaultId(attribute: Key, slot: EquipmentSlotGroup): Key =
            Key.key("sculk", "item/${attribute.namespace()}/${attribute.value()}/$slot")
    }
}
