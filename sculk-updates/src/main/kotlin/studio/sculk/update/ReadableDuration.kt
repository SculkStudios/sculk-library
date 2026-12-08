package studio.sculk.update

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlin.time.Duration

// Server owners edit these files: `6h` reads better than ISO-8601's `PT6H`, which is still accepted.
internal object ReadableDuration : KSerializer<Duration> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("studio.sculk.update.ReadableDuration", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: Duration) = encoder.encodeString(value.toString())

    override fun deserialize(decoder: Decoder): Duration {
        val text = decoder.decodeString()
        return Duration.parseOrNull(text) ?: throw SerializationException("'$text' is not a duration such as 6h or 1h 30m.")
    }
}
