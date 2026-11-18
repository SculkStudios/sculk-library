package studio.sculk.effect

import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.UUID
import kotlin.math.abs

/** Stand-ins for the few server objects effects read without a server, and shared assertions. */
internal object Fixtures {
    /** A player that only knows its id and name; anything else it is asked fails the test. */
    fun player(name: String, id: UUID = UUID.nameUUIDFromBytes(name.toByteArray())): Player = proxy(Player::class.java) { method ->
        when (method.name) {
            "getUniqueId" -> id
            "getName" -> name
            else -> null
        }
    }

    /** A living entity that only knows its id. */
    fun entity(id: UUID = UUID.randomUUID()): LivingEntity = proxy(LivingEntity::class.java) { method ->
        if (method.name == "getUniqueId") id else null
    }

    fun near(expected: Double, actual: Double, tolerance: Double = 1e-9): Boolean = abs(expected - actual) <= tolerance

    fun near(expected: Vec3d, actual: Vec3d, tolerance: Double = 1e-9): Boolean =
        near(expected.x, actual.x, tolerance) && near(expected.y, actual.y, tolerance) && near(expected.z, actual.z, tolerance)

    // Object's methods answer by identity; any other method must be answered by [answer], or the
    // test fails naming it.
    private fun <T> proxy(type: Class<T>, answer: (Method) -> Any?): T {
        val handler = InvocationHandler { self, method, args ->
            when (method.name) {
                "equals" -> self === args?.get(0)
                "hashCode" -> System.identityHashCode(self)
                "toString" -> "fake ${type.simpleName}"
                else -> answer(method) ?: error("the test fake ${type.simpleName} cannot answer ${method.name}")
            }
        }
        return type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type), handler))
    }
}
