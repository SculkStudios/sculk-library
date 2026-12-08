package studio.sculk.cache.valkey

import com.code_intelligence.jazzer.junit.FuzzTest
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import studio.sculk.fuzz.withinBudget

class CacheEventFuzzTest {
    @FuzzTest
    fun `event messages decode exactly or not at all`(input: ByteArray) {
        val event = withinBudget { CacheEvent.decode(input, null) } ?: return
        val name = event.cache.toByteArray(Charsets.UTF_8)
        // A name that is not valid UTF-8 reads with replacement characters and cannot lay out as the bytes it came from.
        val nameAt = HEADER_BYTES
        val sent = input.copyOfRange(nameAt, nameAt + (input[nameAt - 1].toInt() and 0xFF))
        if (!name.contentEquals(sent)) return
        check(event.encode(null).contentEquals(input)) { "The event does not lay out as the message it came from." }
    }

    @FuzzTest
    fun `no input decodes under a signing key it was not signed with`(input: ByteArray) {
        check(withinBudget { CacheEvent.decode(input, signer) } == null) { "An unsigned message decoded as signed." }
    }

    @FuzzTest
    fun `stored values fail to decode only in ways the cache drops`(input: ByteArray) {
        withinBudget {
            for (codec in codecs) {
                try {
                    codec.decode(input)
                } catch (_: RuntimeException) {
                    // The cache catches these and treats the entry as missing.
                }
            }
        }
    }

    private companion object {
        const val HEADER_BYTES = 16 + 1 + 8 + 1
        val signer = CacheSigner(ByteArray(32) { it.toByte() })
        val codecs: List<ValkeyCodec<*>> = listOf(
            ValkeyCodec.cbor(MapSerializer(String.serializer(), ListSerializer(Long.serializer()))),
            ValkeyCodec.cbor(ListSerializer(String.serializer())),
            ValkeyCodec.cbor(MapSerializer(String.serializer(), Long.serializer())),
            ValkeyCodec.cbor(String.serializer()),
        )
    }
}
