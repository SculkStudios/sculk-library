package studio.sculk.entity

import org.bukkit.Material
import org.bukkit.entity.ArmorStand
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Zombie
import org.bukkit.inventory.EntityEquipment
import org.bukkit.inventory.EquipmentSlot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import studio.sculk.annotation.SculkExperimental
import studio.sculk.item.item
import java.lang.reflect.Proxy

@OptIn(SculkExperimental::class)
class EquipmentSecurityTest {
    private val calls = mutableListOf<String>()
    private val sword = item(Material.IRON_SWORD)

    @Test
    fun `a mob's equipment without a drop chance never drops`() {
        val zombie = living(Zombie::class.java)
        zombie.secure(EquipmentSlot.HAND, EquipmentItem(sword))
        zombie.secure(EquipmentSlot.HEAD, EquipmentItem(sword, 0.5f))
        assertEquals(listOf("setDropChance HAND 0.0", "setDropChance HEAD 0.5"), calls)
    }

    @Test
    fun `an armour stand's equipped slot cannot be emptied or swapped by a player`() {
        living(ArmorStand::class.java).secure(EquipmentSlot.CHEST, EquipmentItem(sword))
        assertEquals(listOf("addEquipmentLock CHEST REMOVING_OR_CHANGING"), calls)
    }

    private fun <T : LivingEntity> living(type: Class<T>): T {
        val equipment = fake(EntityEquipment::class.java)
        return type.cast(
            Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
                when (method.name) {
                    "getEquipment" -> equipment
                    else -> record(method.name, args)
                }
            },
        )
    }

    private fun <T> fake(type: Class<T>): T = type.cast(
        Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
            record(method.name, args)
        },
    )

    private fun record(name: String, args: Array<out Any?>?): Any? {
        calls += listOf(name, *args.orEmpty()).joinToString(" ")
        return null
    }
}
