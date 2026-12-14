package docs.pages.guides_config

import docs.given.unreachable
import kotlinx.serialization.Contextual
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.contextual
import studio.sculk.config.ConfigFile
import studio.sculk.config.SculkConfig
import java.nio.file.Path
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours

/** The configuration the first example declares. */
@Serializable
data class Settings(val welcomeMessage: String = "<primary>Welcome!", val maxPlayers: Int = 100)

/** The file being loaded. */
val path: Path get() = unreachable()

/** The plugin's loaded configuration. */
val settings: ConfigFile<Settings> get() = unreachable()

/** A plugin's own value type, with the serializer the plugin wrote for it. */
class Coins(val amount: Long)

object CoinsSerializer : KSerializer<Coins> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("Coins", PrimitiveKind.LONG)

    override fun serialize(encoder: Encoder, value: Coins): Unit = unreachable()

    override fun deserialize(decoder: Decoder): Coins = unreachable()
}
