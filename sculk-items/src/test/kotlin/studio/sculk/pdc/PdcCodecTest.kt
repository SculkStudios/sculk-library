package studio.sculk.pdc

import kotlinx.serialization.Serializable
import kotlinx.serialization.cbor.Cbor
import kotlinx.serialization.encodeToByteArray
import net.kyori.adventure.key.Key
import org.bukkit.Location
import org.bukkit.NamespacedKey
import org.bukkit.World
import org.bukkit.persistence.PersistentDataType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import studio.sculk.getOrThrow
import studio.sculk.testkit.paper.FakePersistentDataContainer
import java.lang.reflect.Proxy
import java.util.UUID

@OptIn(SculkExperimental::class, kotlinx.serialization.ExperimentalSerializationApi::class)
class PdcCodecTest {
    private enum class Tier { BRONZE, SILVER, GOLD }

    @Serializable
    private data class Reward(val item: String, val amount: Int, val note: String? = null)

    @Serializable
    private data class RewardV2(val item: String, val amount: Int, val note: String? = null, val bonus: Int)

    private val container = FakePersistentDataContainer()

    private fun <T : Any> key(name: String, codec: PdcCodec<T>) = PdcKey(NamespacedKey("test", name), codec)

    @Test
    fun `every built-in codec reads back what it wrote`() {
        val id = UUID.randomUUID()
        val cases = listOf<Pair<PdcKey<*>, Any>>(
            key("text", PdcCodec.STRING) to "hello",
            key("flag", PdcCodec.BOOLEAN) to true,
            key("int", PdcCodec.INT) to 42,
            key("long", PdcCodec.LONG) to 9_000_000_000L,
            key("double", PdcCodec.DOUBLE) to 2.5,
            key("uuid", PdcCodec.UUID) to id,
            key("key", PdcCodec.KEY) to Key.key("shop:ruby"),
            key("tier", PdcCodec.enum<Tier>()) to Tier.GOLD,
            key("names", PdcCodec.STRING.list()) to listOf("a", "b"),
            key("tiers", PdcCodec.enum<Tier>().list()) to listOf(Tier.BRONZE, Tier.SILVER),
        )
        cases.forEach { (key, value) ->
            // Each case pairs a key with a value of its own codec's type.
            @Suppress("UNCHECKED_CAST")
            container.write(key as PdcKey<Any>, value)
            assertEquals(value, container.read(key).getOrThrow(), "${key.codec}")
        }
    }

    @Test
    fun `an absent key reads as null`() {
        assertNull(container.read(key("missing", PdcCodec.INT)).getOrThrow())
    }

    @Test
    fun `data of another shape is reported, not thrown`() {
        container.setRaw(NamespacedKey("test", "tier"), "PLATINUM")
        container.setRaw(NamespacedKey("test", "count"), "twelve")
        container.setRaw(NamespacedKey("test", "owner"), byteArrayOf(1, 2, 3))
        container.setRaw(NamespacedKey("test", "home"), "Not A Key!")
        val reads = listOf(
            container.read(key("tier", PdcCodec.enum<Tier>())),
            container.read(key("count", PdcCodec.INT)),
            container.read(key("owner", PdcCodec.UUID)),
            container.read(key("home", PdcCodec.KEY)),
        )
        reads.forEach { assertTrue(it is SculkFailure.InvalidInput, "got $it") }
    }

    @Test
    fun `removing a key leaves the others`() {
        val a = key("a", PdcCodec.INT)
        val b = key("b", PdcCodec.INT)
        container.write(a, 1)
        container.write(b, 2)
        container.remove(a)
        assertNull(container.read(a).getOrThrow())
        assertEquals(2, container.read(b).getOrThrow())
    }

    @Test
    fun `a serializable value reads back what it wrote, nullable fields included`() {
        val rewards = key("rewards", PdcCodec.serializable<List<Reward>>())
        val value = listOf(Reward("ruby", 3), Reward("emerald", 1, note = "first join"))
        container.write(rewards, value)
        assertEquals(value, container.read(rewards).getOrThrow())
    }

    @Test
    fun `a field written by a newer plugin version is skipped when read`() {
        val bytes = Cbor.encodeToByteArray(RewardV2("ruby", 3, bonus = 2))
        container.setRaw(NamespacedKey("test", "reward"), bytes)
        assertEquals(Reward("ruby", 3), container.read(key("reward", PdcCodec.serializable<Reward>())).getOrThrow())
    }

    @Test
    fun `corrupt or truncated CBOR is reported, not thrown`() {
        val reward = key("reward", PdcCodec.serializable<Reward>())
        // A text string declaring 2^31 bytes in five: the decoder would size its buffer by the header.
        val hostile = byteArrayOf(0x7A, 0x80.toByte(), 0, 0, 0)
        val truncated = Cbor.encodeToByteArray(Reward("ruby", 3)).let { it.copyOf(it.size - 2) }
        val missingField = Cbor.encodeToByteArray(mapOf("item" to "ruby"))
        listOf(hostile, truncated, missingField, byteArrayOf()).forEach { bytes ->
            container.setRaw(NamespacedKey("test", "reward"), bytes)
            assertTrue(container.read(reward) is SculkFailure.InvalidInput, "for ${bytes.toList()}")
        }
    }

    @Test
    fun `a location reads back with its world key, position and facing`() {
        val home = key("home", PdcCodec.LOCATION)
        val stored = StoredLocation(Key.key("shop:nether"), 1.5, -60.0, 1e7, yaw = 90f, pitch = -12.5f)
        container.write(home, stored)
        assertEquals(stored, container.read(home).getOrThrow())
    }

    @Test
    fun `a location missing a coordinate is reported, not thrown`() {
        val nested = container.adapterContext.newPersistentDataContainer()
        nested.set(NamespacedKey("sculk", "world"), PersistentDataType.STRING, "minecraft:overworld")
        nested.set(NamespacedKey("sculk", "x"), PersistentDataType.DOUBLE, 1.0)
        container.setRaw(NamespacedKey("test", "home"), nested)
        assertTrue(container.read(key("home", PdcCodec.LOCATION)) is SculkFailure.InvalidInput)
    }

    @Test
    fun `a stored location takes its world's key and moves into any world`() {
        val world = world(NamespacedKey("shop", "arena"))
        val stored = StoredLocation.of(Location(world, 4.0, 65.0, -8.0, 180f, 30f))
        assertEquals(StoredLocation(Key.key("shop:arena"), 4.0, 65.0, -8.0, 180f, 30f), stored)
        val elsewhere = world(NamespacedKey("shop", "lobby"))
        assertEquals(Location(elsewhere, 4.0, 65.0, -8.0, 180f, 30f), stored.at(elsewhere))
    }

    @Test
    fun `storing a location without a world is a programmer error`() {
        assertThrows<IllegalArgumentException> { StoredLocation.of(Location(null, 0.0, 0.0, 0.0)) }
    }

    private fun world(key: NamespacedKey): World = Proxy.newProxyInstance(World::class.java.classLoader, arrayOf(World::class.java)) {
            proxy,
            method,
            args,
        ->
        when (method.name) {
            "getKey" -> key
            "equals" -> proxy === args?.get(0)
            "hashCode" -> System.identityHashCode(proxy)
            "toString" -> "World($key)"
            else -> throw UnsupportedOperationException(method.name)
        }
    } as World
}
