package studio.sculk.config

import kotlinx.serialization.Contextual
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.modules.SerializersModule
import net.kyori.adventure.key.Key
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.getOrThrow
import java.nio.file.Path
import java.util.Locale
import java.util.UUID
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@Serializable
data class Standard(
    val timeout: Duration = 30.seconds,
    @Contextual val grace: java.time.Duration = java.time.Duration.ofMinutes(2),
    @Contextual val owner: UUID = UUID.fromString("123e4567-e89b-12d3-a456-426614174000"),
    @Contextual val locale: Locale = Locale.US,
    @Contextual val folder: Path = Path.of("data", "backups"),
    @Contextual val item: Key = Key.key("minecraft:stone"),
)

class Coins(val amount: Long)

object CoinsSerializer : KSerializer<Coins> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("test.Coins", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: Coins) = encoder.encodeString("${value.amount}c")

    override fun deserialize(decoder: Decoder): Coins {
        val text = decoder.decodeString()
        require(text.endsWith("c")) { "an amount of coins such as 50c" }
        return Coins(text.removeSuffix("c").toLong())
    }
}

@Serializable
data class Shop(@Contextual val price: Coins = Coins(5), val restock: Duration = 1.hours)

class ConfigSerializersTest {
    @TempDir
    lateinit var directory: Path

    private val file get() = directory.resolve("config.yml")

    @Test
    fun `durations, ids, locales, paths and keys are written as an operator would type them`() {
        SculkConfig.load<Standard>(file).getOrThrow()
        val written = file.readText()
        listOf(
            "timeout: 30s",
            "grace: 2m",
            "owner: 123e4567-e89b-12d3-a456-426614174000",
            "locale: en-US",
            "folder: data/backups",
            "item: minecraft:stone",
        ).forEach { line -> assertTrue(line in written, "'$line' missing from:\n$written") }
    }

    @Test
    fun `each reads back what an operator writes, durations with or without spaces and as ISO-8601`() {
        file.writeText(
            "timeout: 1h30m\ngrace: PT45S\nowner: 00000000-0000-0000-0000-000000000001\nlocale: de_DE\nfolder: a/b\nitem: shop:coin\n",
        )
        val value = SculkConfig.load<Standard>(file).getOrThrow().value
        assertEquals(90.minutes, value.timeout)
        assertEquals(java.time.Duration.ofSeconds(45), value.grace)
        assertEquals(UUID(0, 1), value.owner)
        assertEquals(Locale.GERMANY, value.locale)
        assertEquals(Path.of("a", "b"), value.folder)
        assertEquals(Key.key("shop", "coin"), value.item)
    }

    @Test
    fun `a value a serializer refuses is reported at its key with what it expects`() {
        mapOf(
            "timeout: soon" to "a duration such as 30s, 1h 30m or 500ms",
            "owner: steve" to "a UUID such as 123e4567-e89b-12d3-a456-426614174000",
            "item: Shop:Coin" to "a key such as minecraft:stone, in lower case",
        ).forEach { (line, expected) ->
            file.writeText("$line\n")
            val failure = SculkConfig.load<Standard>(file)
            assertTrue(failure is InvalidConfig, "$line: $failure")
            assertEquals(line.substringBefore(':'), (failure as InvalidConfig).path)
            assertEquals(expected, failure.expected)
            assertEquals(1, failure.line)
        }
    }

    @Test
    fun `a plugin adds serializers of its own beside the defaults`() {
        file.writeText("price: 50c\nrestock: 2h\n")
        val shop = SculkConfig.load<Shop>(file) { serializers = SerializersModule { contextual(Coins::class, CoinsSerializer) } }
            .getOrThrow().value
        assertEquals(50, shop.price.amount)
        assertEquals(2.hours, shop.restock)
    }

    @Test
    fun `a contextual setting is offered to an editor as text`() {
        val config = SculkConfig.load<Standard>(file).getOrThrow()
        val timeout = config.fields().single { it.path == "timeout" }
        assertEquals(ConfigField.Kind.TEXT, timeout.kind)
        assertEquals("30s", timeout.current)
        assertEquals(ConfigField.Kind.TEXT, config.fields().single { it.path == "owner" }.kind)
    }
}
