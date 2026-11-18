package studio.sculk.effect.adapter

import net.kyori.adventure.key.Key
import org.bukkit.Color
import org.bukkit.NamespacedKey
import org.bukkit.attribute.Attribute
import org.bukkit.attribute.AttributeModifier
import org.bukkit.entity.LivingEntity
import studio.sculk.effect.WaypointAdapter

/** Paper 1.21.11 and later: waypoint style, colour and transmit range. Instantiated by name only. */
internal class PaperWaypointAdapter : WaypointAdapter {
    override fun style(entity: LivingEntity): Key = entity.getWaypointStyle()

    override fun color(entity: LivingEntity): Color? = entity.getWaypointColor()

    override fun setStyle(entity: LivingEntity, style: Key) {
        entity.setWaypointStyle(style)
    }

    override fun setColor(entity: LivingEntity, color: Color?) {
        entity.setWaypointColor(color)
    }

    // Every living entity has the attribute, at 0 for mobs; a changed value makes the server track or
    // untrack the entity as a waypoint at once. Transient modifiers are never saved with the entity.
    override fun modifyRange(entity: LivingEntity, key: NamespacedKey, amount: Double, multiply: Boolean): Boolean {
        val range = entity.getAttribute(Attribute.WAYPOINT_TRANSMIT_RANGE) ?: return false
        range.removeModifier(key)
        val operation = if (multiply) AttributeModifier.Operation.MULTIPLY_SCALAR_1 else AttributeModifier.Operation.ADD_NUMBER
        range.addTransientModifier(AttributeModifier(key, amount, operation))
        return true
    }

    override fun unmodifyRange(entity: LivingEntity, key: NamespacedKey) {
        entity.getAttribute(Attribute.WAYPOINT_TRANSMIT_RANGE)?.removeModifier(key)
    }
}
