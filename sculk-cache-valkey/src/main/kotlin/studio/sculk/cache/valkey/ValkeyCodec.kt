package studio.sculk.cache.valkey

import kotlinx.serialization.KSerializer
import kotlinx.serialization.cbor.Cbor
import studio.sculk.annotation.SculkExperimental

/**
 * How a key or value becomes bytes in Valkey. Every server sharing a cache uses the same codec, and
 * equal keys encode to equal bytes. [decode] throws for bytes it cannot read; the cache treats such
 * an entry as missing.
 */
@SculkExperimental
public interface ValkeyCodec<T : Any> {
    public fun encode(value: T): ByteArray

    public fun decode(bytes: ByteArray): T

    @SculkExperimental
    public companion object {
        private val CBOR = Cbor { ignoreUnknownKeys = true }

        /** CBOR through [serializer]: compact, and tolerant of fields added later. */
        public fun <T : Any> cbor(serializer: KSerializer<T>): ValkeyCodec<T> = object : ValkeyCodec<T> {
            override fun encode(value: T): ByteArray = CBOR.encodeToByteArray(serializer, value)

            override fun decode(bytes: ByteArray): T = CBOR.decodeFromByteArray(serializer, bytes)
        }
    }
}
