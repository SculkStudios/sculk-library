package studio.sculk.entity

import org.bukkit.Bukkit
import org.bukkit.entity.ArmorStand
import org.bukkit.entity.Entity
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Mob
import org.bukkit.inventory.EquipmentSlot
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.WrongContextException
import studio.sculk.failureOrNull
import studio.sculk.item.ItemSpec
import studio.sculk.text.Text

/**
 * An item an entity wears or holds, and the chance it drops when the entity dies: 0 never, 1
 * always. Null is never too, not Minecraft's 8.5 %, so a plugin's item is not farmed from the mobs
 * that wear it. Only a mob has drop chances; an armour stand's equipped slots are locked instead.
 */
@SculkExperimental
public class EquipmentItem(public val item: ItemSpec, public val dropChance: Float? = null) {
    init {
        require(dropChance == null || dropChance in 0f..1f) { "a drop chance is 0 to 1, was $dropChance" }
    }

    override fun equals(other: Any?): Boolean = other is EquipmentItem && other.item == item && other.dropChance == dropChance

    override fun hashCode(): Int = 31 * item.hashCode() + dropChance.hashCode()

    override fun toString(): String = "EquipmentItem(${item.type}, dropChance=$dropChance)"
}

/**
 * Puts [item] in [slot], built with [text]. Runs on the thread that owns the entity, which it checks.
 *
 * [SculkFailure.InvalidInput] when this kind of entity has no such slot (a zombie has no `BODY`) or
 * the server cannot build the item ([ItemSpec.check]). Throws [IllegalArgumentException] for a drop
 * chance on an entity that is not a [Mob], which Paper refuses.
 */
@SculkExperimental
public fun LivingEntity.equip(slot: EquipmentSlot, item: EquipmentItem, text: Text = Text.DEFAULT): SculkResult<Unit> {
    require(item.dropChance == null || this is Mob) { "only a mob has drop chances; ${type.key} is not one" }
    requireOwner(this, "Equipping an entity")
    item.item.check().failureOrNull()?.let { return it }
    unusableSlot(this, slot)?.let { return it }
    applyEquipment(slot, item, text)
    return SculkResult.ok()
}

/** The failure for a [slot] this entity cannot use, or null. */
internal fun unusableSlot(entity: LivingEntity, slot: EquipmentSlot): SculkFailure? = if (entity.canUseEquipmentSlot(slot)) {
    null
} else {
    SculkFailure.InvalidInput("equipment slot $slot", "a slot ${entity.type.key} can use", "a slot it does not have")
}

/** Puts [item] in [slot]; the caller owns the entity and has checked the slot and the item. */
internal fun LivingEntity.applyEquipment(slot: EquipmentSlot, item: EquipmentItem, text: Text) {
    val equipment = checkNotNull(equipment) { "${type.key} can use slot $slot but has no equipment" }
    equipment.setItem(slot, item.item.create(text))
    secure(slot, item)
}

/** Keeps the item in [slot] from leaving the entity other than as [item] allows: a drop chance, never by hand. */
internal fun LivingEntity.secure(slot: EquipmentSlot, item: EquipmentItem) {
    when (this) {
        is Mob -> checkNotNull(equipment) { "${type.key} is a mob without equipment" }.setDropChance(slot, item.dropChance ?: 0f)
        is ArmorStand -> addEquipmentLock(slot, ArmorStand.LockType.REMOVING_OR_CHANGING)
    }
}

/** Throws [WrongContextException] unless the calling thread owns [entity]: the main thread on Paper, its region on Folia and Canvas. */
internal fun requireOwner(entity: Entity, operation: String) {
    if (Bukkit.isOwnedByCurrentRegion(entity)) return
    throw WrongContextException(operation, "the thread that owns ${entity.type.key} ${entity.uniqueId}")
}
