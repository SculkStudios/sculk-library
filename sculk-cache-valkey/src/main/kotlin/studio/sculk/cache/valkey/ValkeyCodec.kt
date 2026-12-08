package studio.sculk.cache.valkey

import kotlinx.serialization.KSerializer
import kotlinx.serialization.cbor.Cbor
import studio.sculk.CborBounds
import studio.sculk.annotation.SculkExperimental

/**
 * How a key or value becomes bytes in Valkey. Every server sharing a cache uses the same codec, and
 * equal keys encode to equal bytes. [decode] throws for bytes it cannot read; the cache treats such
 * an entry as missing.
 */
@SculkExperimental
public interface ValkeyCodec<T : Any> {
    /** The bytes for [value]; equal values give equal bytes. */
    public fun encode(value: T): ByteArray

    /** The value [bytes] hold, or throws when they do not hold one this codec wrote. */
    public fun decode(bytes: ByteArray): T

    @SculkExperimental
    public companion object {
        private val CBOR = Cbor { ignoreUnknownKeys = true }

        /** CBOR through [serializer]: compact, and tolerant of fields added later. */
        public fun <T : Any> cbor(serializer: KSerializer<T>): ValkeyCodec<T> = object : ValkeyCodec<T> {
            override fun encode(value: T): ByteArray = CBOR.encodeToByteArray(serializer, value)

            override fun decode(bytes: ByteArray): T {
                require(CborBounds.fits(bytes)) { "The bytes are not one CBOR value of a size they can hold." }
                return CBOR.decodeFromByteArray(serializer, bytes)
            }
        }
    }
}
