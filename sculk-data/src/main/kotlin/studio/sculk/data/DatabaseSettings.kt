package studio.sculk.data

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.Secret
import studio.sculk.annotation.SculkExperimental
import studio.sculk.flatMap
import java.nio.file.InvalidPathException
import java.nio.file.Path
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** An engine a [DatabaseSettings] file can name, with the port its server listens on by default. */
@SculkExperimental
@Serializable
public enum class DatabaseEngine(public val defaultPort: Int?) {
    @SerialName("sqlite")
    SQLITE(null),

    @SerialName("mysql")
    MYSQL(3306),

    @SerialName("mariadb")
    MARIADB(3306),

    @SerialName("postgresql")
    POSTGRESQL(5432),
    ;

    /** Holds the serializer the serialization plugin generates. */
    @SculkExperimental
    public companion object
}

/**
 * The database section of a configuration file, for server owners to edit: which [engine], where it
 * is, and the pool. [toConfig] turns it into a [DatabaseConfig] with the driver the plugin ships.
 *
 * SQLite reads [file], relative to the plugin's data folder; the server engines read [host], [port]
 * (the engine's default when null), [database], [username] and [password]. [password] is a [Secret]:
 * `sculk-config` reads it from the file and never echoes it in an error, and it prints as redacted.
 * Durations read as `30s`, `10m` or `1h 30m`.
 */
@SculkExperimental
@Serializable
public class DatabaseSettings(
    public val engine: DatabaseEngine = DatabaseEngine.SQLITE,
    public val file: String = "data.db",
    public val host: String = "localhost",
    public val port: Int? = null,
    public val database: String = "minecraft",
    public val username: String = "minecraft",
    @Serializable(with = SecretText::class)
    public val password: Secret = Secret(""),
    public val pool: PoolSettings = PoolSettings(),
) {
    /**
     * The config for these settings, from the first of [drivers] for [engine], with [pool] applied and
     * named [name]. Fails with [SculkFailure.MissingIntegration] when no driver serves [engine], and
     * with [SculkFailure.InvalidInput] for a host, port, database or pool value the engine or the pool
     * would refuse, or a [file] that is not inside [dataFolder].
     */
    public fun toConfig(
        dataFolder: Path,
        vararg drivers: DatabaseDriver,
        name: String = engine.name.lowercase(),
    ): SculkResult<DatabaseConfig> {
        val driver = drivers.firstOrNull { it.engine == engine } ?: return SculkFailure.MissingIntegration(
            "the ${engine.name.lowercase()} driver module",
            hint = "This plugin was built without ${engine.name.lowercase()} support; pick one of " +
                "${drivers.mapNotNull { it.engine?.name?.lowercase() }} as the engine.",
        )
        return driver.configure(this, dataFolder).flatMap { config -> pool.applyTo(config, name) }
    }

    /**
     * [file] resolved inside [dataFolder]. Fails with [SculkFailure.InvalidInput] for a path that is
     * not one, or that leads out of [dataFolder], such as `../other/data.db` or an absolute path.
     */
    public fun fileIn(dataFolder: Path): SculkResult<Path> {
        val folder = dataFolder.toAbsolutePath().normalize()
        val resolved = try {
            folder.resolve(file).normalize()
        } catch (_: InvalidPathException) {
            null
        }
        // A config file is edited by hand; a path out of the data folder could point a plugin at another's data.
        if (file.isBlank() || resolved == null || !resolved.startsWith(folder) || resolved == folder) {
            return SculkFailure.InvalidInput("database.file", "a file name inside the plugin's folder, such as data.db", "'$file'")
        }
        return SculkResult.success(resolved)
    }

    override fun toString(): String =
        "DatabaseSettings(engine=$engine, file=$file, host=$host, port=$port, database=$database, username=$username, " +
            "password=$password, pool=$pool)"

    /** Holds the serializer the serialization plugin generates. */
    @SculkExperimental
    public companion object
}

/** The pool part of [DatabaseSettings]; each value is the [DatabaseConfig] value of the same name. SQLite always uses one connection. */
@SculkExperimental
@Serializable
public class PoolSettings(
    public val size: Int = 10,
    @Serializable(with = ReadableDuration::class)
    public val connectionTimeout: Duration = 30.seconds,
    @Serializable(with = ReadableDuration::class)
    public val idleTimeout: Duration = 10.minutes,
    @Serializable(with = ReadableDuration::class)
    public val maxLifetime: Duration = 30.minutes,
    @Serializable(with = ReadableDuration::class)
    public val queryTimeout: Duration = 1.minutes,
) {
    internal fun applyTo(config: DatabaseConfig, name: String): SculkResult<DatabaseConfig> = try {
        SculkResult.success(
            config.with {
                this.name = name
                maximumPoolSize = size
                connectionTimeout = this@PoolSettings.connectionTimeout
                idleTimeout = this@PoolSettings.idleTimeout
                maxLifetime = this@PoolSettings.maxLifetime
                queryTimeout = this@PoolSettings.queryTimeout
            },
        )
    } catch (refused: IllegalArgumentException) {
        SculkFailure.InvalidInput("database.pool", refused.message ?: "a value the pool accepts", toString())
    }

    override fun toString(): String = "PoolSettings(size=$size, connectionTimeout=$connectionTimeout, idleTimeout=$idleTimeout, " +
        "maxLifetime=$maxLifetime, queryTimeout=$queryTimeout)"

    /** Holds the serializer the serialization plugin generates. */
    @SculkExperimental
    public companion object
}

// sculk-config recognises this serial name and never echoes the value in an error.
internal object SecretText : KSerializer<Secret> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("studio.sculk.Secret", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: Secret) = encoder.encodeString(value.reveal())

    override fun deserialize(decoder: Decoder): Secret = Secret(decoder.decodeString())
}

// Server owners edit these files: `30s` reads better than ISO-8601's `PT30S`, which is still accepted.
internal object ReadableDuration : KSerializer<Duration> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("studio.sculk.data.ReadableDuration", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: Duration) = encoder.encodeString(value.toString())

    override fun deserialize(decoder: Decoder): Duration {
        val text = decoder.decodeString()
        return Duration.parseOrNull(text) ?: throw SerializationException("'$text' is not a duration such as 30s or 1h 30m.")
    }
}
