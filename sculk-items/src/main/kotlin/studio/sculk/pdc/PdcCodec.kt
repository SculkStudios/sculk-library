package studio.sculk.pdc

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.cbor.Cbor
import kotlinx.serialization.serializer
import net.kyori.adventure.key.Key
import org.bukkit.NamespacedKey
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataAdapterContext
import org.bukkit.persistence.PersistentDataContainer
import org.bukkit.persistence.PersistentDataType
import studio.sculk.CborBounds
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkStable
import java.nio.ByteBuffer
import java.util.UUID

/**
 * How a value of type [T] is stored in a persistent data container. Built-in codecs cover Paper's
 * primitive types plus UUIDs, keys, enums, lists, item stacks, locations and any `@Serializable` class;
 * [map] derives a codec from an existing one.
 *
 * Stored data is input: a value written by an older plugin version, another plugin or a hand-edited
 * world can have any shape, so reading never throws for bad data and reports it instead.
 */
@SculkStable
public class PdcCodec<T : Any> internal constructor(internal val type: PersistentDataType<*, T>, public val description: String) {
    /** A list of values stored with this codec. */
    public fun list(): PdcCodec<List<T>> = PdcCodec(PersistentDataType.LIST.listTypeFrom(type), "a list of $description")

    /**
     * Stores [R] as [T]. [decode] may throw for a stored value that is not a valid [R], such as an
     * unknown enum name; the read reports it as invalid data.
     */
    public fun <R : Any> map(type: Class<R>, description: String, encode: (R) -> T, decode: (T) -> R): PdcCodec<R> =
        PdcCodec(Mapped(this.type, type, encode, decode), description)

    override fun toString(): String = "PdcCodec($description)"

    @SculkStable
    public companion object {
        public val STRING: PdcCodec<String> = PdcCodec(PersistentDataType.STRING, "text")
        public val BOOLEAN: PdcCodec<Boolean> = PdcCodec(PersistentDataType.BOOLEAN, "true or false")
        public val BYTE: PdcCodec<Byte> = PdcCodec(PersistentDataType.BYTE, "a byte")
        public val SHORT: PdcCodec<Short> = PdcCodec(PersistentDataType.SHORT, "a short whole number")
        public val INT: PdcCodec<Int> = PdcCodec(PersistentDataType.INTEGER, "a whole number")
        public val LONG: PdcCodec<Long> = PdcCodec(PersistentDataType.LONG, "a long whole number")
        public val FLOAT: PdcCodec<Float> = PdcCodec(PersistentDataType.FLOAT, "a decimal number")
        public val DOUBLE: PdcCodec<Double> = PdcCodec(PersistentDataType.DOUBLE, "a decimal number")
        public val BYTES: PdcCodec<ByteArray> = PdcCodec(PersistentDataType.BYTE_ARRAY, "bytes")

        /** A UUID as 16 bytes, the most compact form and the one vanilla uses for UUID arrays' content. */
        public val UUID: PdcCodec<UUID> = BYTES.map(java.util.UUID::class.java, "a UUID", ::uuidBytes, ::bytesUuid)

        /** A namespaced key as `namespace:value` text. */
        public val KEY: PdcCodec<Key> = STRING.map(Key::class.java, "a namespaced key", Key::asString) { Key.key(it) }

        /** An enum constant by name, so reordering constants never changes what stored data means. */
        public fun <E : Enum<E>> enum(type: Class<E>): PdcCodec<E> = STRING.map(
            type,
            "one of ${type.enumConstants.joinToString {
                it.name
            }}",
            { it.name },
        ) { name -> java.lang.Enum.valueOf(type, name) }

        /** [enum] for a reified type. */
        public inline fun <reified E : Enum<E>> enum(): PdcCodec<E> = enum(E::class.java)

        /**
         * An item stack in Paper's byte form, upgraded to the running version when read. An empty
         * stack cannot be stored: remove the key instead. A stack saved by a newer version reads as
         * invalid data.
         */
        @SculkExperimental
        public val ITEM_STACK: PdcCodec<ItemStack> =
            BYTES.map(ItemStack::class.java, "an item stack", ItemStack::serializeAsBytes, ItemStack::deserializeBytes)

        /**
         * A position and facing with its world's key, in a nested container. Reading never looks the
         * world up, so a location in a world that is not loaded still reads; [StoredLocation.toLocationOrNull]
         * answers whether the world is there.
         */
        @SculkExperimental
        public val LOCATION: PdcCodec<StoredLocation> = PdcCodec(LocationType, "a location")

        /**
         * A `@Serializable` value as compact CBOR. Fields the class no longer declares are skipped, so
         * data written by a newer plugin version still reads; a missing required field, or bytes that
         * are not CBOR, read as invalid data.
         */
        @SculkExperimental
        public inline fun <reified T : Any> serializable(): PdcCodec<T> = serializable(serializer<T>(), T::class.java)

        /** [serializable] with an explicit [serializer], for a type whose serializer is not looked up by type. */
        @SculkExperimental
        @OptIn(ExperimentalSerializationApi::class)
        public fun <T : Any> serializable(serializer: KSerializer<T>, type: Class<T>): PdcCodec<T> = BYTES.map(
            type,
            "${serializer.descriptor.serialName} as CBOR",
            { cbor.encodeToByteArray(serializer, it) },
        ) { bytes ->
            // Stored bytes are input: refuse a declared length the bytes cannot hold before the
            // decoder sizes an allocation by it.
            require(CborBounds.fits(bytes)) { "${bytes.size} bytes that are not one complete CBOR value" }
            cbor.decodeFromByteArray(serializer, bytes)
        }

        @OptIn(ExperimentalSerializationApi::class)
        private val cbor = Cbor { ignoreUnknownKeys = true }

        private fun uuidBytes(uuid: UUID): ByteArray =
            ByteBuffer.allocate(16).putLong(uuid.mostSignificantBits).putLong(uuid.leastSignificantBits).array()

        private fun bytesUuid(bytes: ByteArray): UUID {
            require(bytes.size == 16) { "a UUID is 16 bytes, found ${bytes.size}" }
            val buffer = ByteBuffer.wrap(bytes)
            return UUID(buffer.long, buffer.long)
        }
    }

    private class Mapped<P : Any, T : Any, R : Any>(
        private val base: PersistentDataType<P, T>,
        private val complex: Class<R>,
        private val encode: (R) -> T,
        private val decode: (T) -> R,
    ) : PersistentDataType<P, R> {
        override fun getPrimitiveType(): Class<P> = base.primitiveType

        override fun getComplexType(): Class<R> = complex

        override fun toPrimitive(complex: R, context: PersistentDataAdapterContext): P = base.toPrimitive(encode(complex), context)

        override fun fromPrimitive(primitive: P, context: PersistentDataAdapterContext): R = decode(base.fromPrimitive(primitive, context))
    }

    @OptIn(SculkExperimental::class)
    private object LocationType : PersistentDataType<PersistentDataContainer, StoredLocation> {
        private val WORLD = NamespacedKey("sculk", "world")
        private val X = NamespacedKey("sculk", "x")
        private val Y = NamespacedKey("sculk", "y")
        private val Z = NamespacedKey("sculk", "z")
        private val YAW = NamespacedKey("sculk", "yaw")
        private val PITCH = NamespacedKey("sculk", "pitch")

        override fun getPrimitiveType(): Class<PersistentDataContainer> = PersistentDataContainer::class.java

        override fun getComplexType(): Class<StoredLocation> = StoredLocation::class.java

        override fun toPrimitive(complex: StoredLocation, context: PersistentDataAdapterContext): PersistentDataContainer =
            context.newPersistentDataContainer().apply {
                set(WORLD, PersistentDataType.STRING, complex.world.asString())
                set(X, PersistentDataType.DOUBLE, complex.x)
                set(Y, PersistentDataType.DOUBLE, complex.y)
                set(Z, PersistentDataType.DOUBLE, complex.z)
                set(YAW, PersistentDataType.FLOAT, complex.yaw)
                set(PITCH, PersistentDataType.FLOAT, complex.pitch)
            }

        override fun fromPrimitive(primitive: PersistentDataContainer, context: PersistentDataAdapterContext): StoredLocation =
            StoredLocation(
                Key.key(primitive.required(WORLD, PersistentDataType.STRING)),
                primitive.required(X, PersistentDataType.DOUBLE),
                primitive.required(Y, PersistentDataType.DOUBLE),
                primitive.required(Z, PersistentDataType.DOUBLE),
                primitive.required(YAW, PersistentDataType.FLOAT),
                primitive.required(PITCH, PersistentDataType.FLOAT),
            )

        private fun <T : Any> PersistentDataContainer.required(key: NamespacedKey, type: PersistentDataType<T, T>): T =
            requireNotNull(get(key, type)) { "a location without ${key.value()}" }
    }
}
