package studio.sculk.cache.valkey

import com.code_intelligence.jazzer.junit.FuzzTest
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import studio.sculk.fuzz.withinBudget
import java.nio.ByteBuffer

class CacheEventFuzzTest {
    @FuzzTest
    fun `event messages decode exactly or not at all`(input: ByteArray) {
        val event = withinBudget { CacheEvent.decode(input) } ?: return
        val name = event.cache.toByteArray(Charsets.UTF_8)
        // A name that is not valid UTF-8 reads with replacement characters and cannot lay out as the bytes it came from.
        val sent = input.copyOfRange(SENDER_BYTES + 2, SENDER_BYTES + 2 + (input[SENDER_BYTES + 1].toInt() and 0xFF))
        if (!name.contentEquals(sent)) return
        val laidOut = ByteBuffer.allocate(input.size).put(event.sender).put(event.kind).put(name.size.toByte()).put(name)
            .putInt(event.key.size).put(event.key).put(event.payload).array()
        check(laidOut.contentEquals(input)) { "The event does not lay out as the message it came from." }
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
        const val SENDER_BYTES = 16
        val codecs: List<ValkeyCodec<*>> = listOf(
            ValkeyCodec.cbor(MapSerializer(String.serializer(), ListSerializer(Long.serializer()))),
            ValkeyCodec.cbor(ListSerializer(String.serializer())),
            ValkeyCodec.cbor(MapSerializer(String.serializer(), Long.serializer())),
            ValkeyCodec.cbor(String.serializer()),
        )
    }
}
