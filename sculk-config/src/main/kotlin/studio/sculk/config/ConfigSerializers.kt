package studio.sculk.config

import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.SerializersModuleBuilder
import net.kyori.adventure.key.Key
import studio.sculk.annotation.SculkStable
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.time.DateTimeException
import java.time.DayOfWeek
import java.time.LocalTime
import java.time.ZoneId
import java.util.Locale
import java.util.UUID
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.time.Duration
import kotlin.time.toJavaDuration
import kotlin.time.toKotlinDuration

/**
 * The serializers every configuration file has, for types kotlinx.serialization does not cover or
 * writes in a form an operator should not have to type:
 *
 * - `kotlin.time.Duration` and `java.time.Duration` as `30s`, `1h 30m` or `500ms`, read with or
 *   without spaces and also as ISO-8601 (`PT30S`);
 * - `UUID` in its hyphenated form, `Locale` as a language tag (`en-US`, `en_US` also read), `Path`
 *   with `/` separators;
 * - an Adventure `Key` as `namespace:value`, when Adventure is on the classpath, as it is on every
 *   Paper and Velocity server.
 * - `ZoneId` as a region or offset (`Europe/Amsterdam`, `UTC`, `+02:00`), `LocalTime` as `09:30` or
 *   `21:00:15` (`9:30` also read), and `DayOfWeek` as `monday`, read in any case and also as `mon`; a
 *   `DayOfWeek` property not marked `@Contextual` is read as any enum is, by its full name.
 *
 * A `kotlin.time.Duration` property needs nothing more. The others have no serializer of their own,
 * so the property is marked `@Contextual`, or the file declares
 * `@file:UseContextualSerialization(UUID::class, Path::class)`. A plugin adds serializers of its own
 * through [ConfigOptions.serializers].
 */
@SculkStable
public object ConfigSerializers {
    // Adventure is compile-only: a config read outside a server must not fail for want of it. Declared
    // before DEFAULT, which reads it while the object initialises.
    private val ADVENTURE: Boolean = try {
        Class.forName("net.kyori.adventure.key.Key", false, ConfigSerializers::class.java.classLoader)
        true
    } catch (_: ClassNotFoundException) {
        false
    }

    /** Every serializer listed above, as contextual serializers. */
    public val DEFAULT: SerializersModule = SerializersModule {
        contextual(Duration::class, KotlinDurationSerializer)
        contextual(java.time.Duration::class, JavaDurationSerializer)
        contextual(UUID::class, UuidSerializer)
        contextual(Locale::class, LocaleSerializer)
        contextual(Path::class, PathSerializer)
        contextual(ZoneId::class, ZoneIdSerializer)
        contextual(LocalTime::class, LocalTimeSerializer)
        contextual(DayOfWeek::class, DayOfWeekSerializer)
        if (ADVENTURE) addKey()
    }

    private fun SerializersModuleBuilder.addKey() = contextual(Key::class, KeySerializer)
}

/**
 * `kotlin.time.Duration` has a serializer of its own, writing ISO-8601 (`PT30S`); a file reads and
 * writes it through the module's instead, so a property needs no `@Contextual` and an operator types `30s`.
 */
internal object Durations {
    private const val NAME = "kotlin.time.Duration"

    // The serial name proves T is Duration.
    @Suppress("UNCHECKED_CAST")
    fun <T> reader(deserializer: DeserializationStrategy<T>, module: SerializersModule): DeserializationStrategy<T> {
        if (deserializer.descriptor.serialName != NAME) return deserializer
        return module.getContextual(Duration::class) as DeserializationStrategy<T>? ?: deserializer
    }

    // The serial name proves T is Duration.
    @Suppress("UNCHECKED_CAST")
    fun <T> writer(serializer: SerializationStrategy<T>, module: SerializersModule): SerializationStrategy<T> {
        if (serializer.descriptor.serialName != NAME) return serializer
        return module.getContextual(Duration::class) as SerializationStrategy<T>? ?: serializer
    }
}

internal abstract class TextSerializer<T : Any>(name: String) : KSerializer<T> {
    final override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("studio.sculk.config.$name", PrimitiveKind.STRING)

    abstract fun read(text: String): T

    abstract fun write(value: T): String

    final override fun deserialize(decoder: Decoder): T = read(decoder.decodeString().trim())

    final override fun serialize(encoder: Encoder, value: T): Unit = encoder.encodeString(write(value))
}

internal object KotlinDurationSerializer : TextSerializer<Duration>("Duration") {
    private val COMPACT = Regex("(?<=[a-z])(?=[-+]?\\d)")

    override fun read(text: String): Duration {
        val parsed = Duration.parseOrNull(text) ?: Duration.parseOrNull(text.replace(COMPACT, " "))
        return requireNotNull(parsed?.takeIf { it.isFinite() }) { "a duration such as 30s, 1h 30m or 500ms" }
    }

    override fun write(value: Duration): String = value.toString()
}

internal object JavaDurationSerializer : TextSerializer<java.time.Duration>("JavaDuration") {
    override fun read(text: String): java.time.Duration = KotlinDurationSerializer.read(text).toJavaDuration()

    override fun write(value: java.time.Duration): String = KotlinDurationSerializer.write(value.toKotlinDuration())
}

internal object UuidSerializer : TextSerializer<UUID>("UUID") {
    private val FORM = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")

    override fun read(text: String): UUID {
        require(FORM.matches(text)) { "a UUID such as 123e4567-e89b-12d3-a456-426614174000" }
        return UUID.fromString(text)
    }

    override fun write(value: UUID): String = value.toString()
}

internal object LocaleSerializer : TextSerializer<Locale>("Locale") {
    override fun read(text: String): Locale {
        val locale = Locale.forLanguageTag(text.replace('_', '-'))
        require(text.isNotEmpty() && locale.language.isNotEmpty()) { "a language tag such as en-US" }
        return locale
    }

    override fun write(value: Locale): String = value.toLanguageTag()
}

internal object PathSerializer : TextSerializer<Path>("Path") {
    override fun read(text: String): Path {
        require(text.isNotEmpty()) { "a file path" }
        return try {
            Path.of(text)
        } catch (_: InvalidPathException) {
            throw IllegalArgumentException("a file path this system accepts")
        }
    }

    override fun write(value: Path): String = value.invariantSeparatorsPathString
}

internal object KeySerializer : TextSerializer<Key>("Key") {
    override fun read(text: String): Key {
        require(Key.parseable(text)) { "a key such as minecraft:stone, in lower case" }
        return Key.key(text)
    }

    override fun write(value: Key): String = value.asString()
}

internal object ZoneIdSerializer : TextSerializer<ZoneId>("ZoneId") {
    private const val EXPECTED = "a time zone such as Europe/Amsterdam, UTC or +02:00"

    override fun read(text: String): ZoneId {
        require(text.isNotEmpty()) { EXPECTED }
        return try {
            ZoneId.of(text)
        } catch (_: DateTimeException) {
            throw IllegalArgumentException(EXPECTED)
        }
    }

    override fun write(value: ZoneId): String = value.id
}

internal object LocalTimeSerializer : TextSerializer<LocalTime>("LocalTime") {
    private val FORM = Regex("""\d{1,2}:\d{2}(:\d{2})?""")

    override fun read(text: String): LocalTime {
        val expected = "a time of day such as 09:30 or 21:00:15"
        require(FORM.matches(text)) { expected }
        return try {
            LocalTime.parse(if (text.indexOf(':') == 1) "0$text" else text)
        } catch (_: DateTimeException) {
            throw IllegalArgumentException(expected)
        }
    }

    // LocalTime writes seconds only when they are not zero, and never a fraction a file was not given.
    override fun write(value: LocalTime): String = value.withNano(0).toString()
}

internal object DayOfWeekSerializer : TextSerializer<DayOfWeek>("DayOfWeek") {
    override fun read(text: String): DayOfWeek {
        val name = text.uppercase(Locale.ROOT)
        val day = DayOfWeek.entries.firstOrNull { it.name == name || (name.length == 3 && it.name.startsWith(name)) }
        return requireNotNull(day) { "a day of the week such as monday or mon" }
    }

    override fun write(value: DayOfWeek): String = value.name.lowercase(Locale.ROOT)
}
