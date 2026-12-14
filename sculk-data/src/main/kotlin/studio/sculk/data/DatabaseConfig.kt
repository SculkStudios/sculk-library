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
import studio.sculk.config.Comment
import studio.sculk.flatMap
import java.nio.file.InvalidPathException
import java.nio.file.Path
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** An engine a [DatabaseConfig] file can name, with the port its server listens on by default. */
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
 * How a [DatabaseConfig] encrypts its connection to a database server, set on each driver as its own
 * property: MySQL's `sslMode`, MariaDB's `sslMode` and PostgreSQL's `sslmode`. SQLite has no
 * connection and ignores it.
 *
 * | Value | MySQL | MariaDB | PostgreSQL |
 * | --- | --- | --- | --- |
 * | [DEFAULT] | not set | not set | not set |
 * | [DISABLED] | `DISABLED` | `disable` | `disable` |
 * | [PREFERRED] | `PREFERRED` | `allow` | `prefer` |
 * | [REQUIRED] | `REQUIRED` | `trust` | `require` |
 * | [VERIFY_CA] | `VERIFY_CA` | `verify-ca` | `verify-ca` |
 * | [VERIFY_FULL] | `VERIFY_IDENTITY` | `verify-full` | `verify-full` |
 *
 * A property of the same name the plugin sets afterwards through [DatabaseSettings.with] replaces it.
 */
@SculkExperimental
@Serializable
public enum class DatabaseTls {
    /**
     * Sets nothing, so the driver decides: MySQL and PostgreSQL encrypt when the server offers TLS, and MariaDB
     * Connector/J 4 requires verified TLS.
     */
    @SerialName("default")
    DEFAULT,

    /** Never encrypts. */
    @SerialName("disabled")
    DISABLED,

    /**
     * Encrypts when the server offers TLS, and connects unencrypted otherwise. On MariaDB, whose only such mode is
     * `allow`, an offered TLS connection is also verified like [VERIFY_FULL], so a self-signed certificate fails
     * there: use [REQUIRED] or the driver's trust store for one.
     */
    @SerialName("preferred")
    PREFERRED,

    /** Always encrypts, without checking the server's certificate. */
    @SerialName("required")
    REQUIRED,

    /** Always encrypts, and checks that a trusted authority signed the server's certificate. */
    @SerialName("verify-ca")
    VERIFY_CA,

    /** As [VERIFY_CA], and checks that the certificate names the host connected to. */
    @SerialName("verify-full")
    VERIFY_FULL,
    ;

    /** Holds the serializer the serialization plugin generates. */
    @SculkExperimental
    public companion object
}

/**
 * The database section of a configuration file, for server owners to edit: which [engine], where it
 * is, how the connection is encrypted, and the pool. [toSettings] turns it into a [DatabaseSettings]
 * with the driver the plugin ships. Each key carries a comment, so a generated file explains itself.
 *
 * SQLite reads [file], relative to the plugin's data folder; the server engines read [host], [port]
 * (the engine's default when null), [database], [username], [password] and [tls]. [password] is a
 * [Secret]: `sculk-config` reads it from the file and never echoes it in an error, and it prints as
 * redacted. Durations read as `30s`, `10m` or `1h 30m`.
 */
@SculkExperimental
@Serializable
public class DatabaseConfig(
    @Comment("Where the plugin keeps its data: sqlite, mysql, mariadb or postgresql. SQLite needs no database server.")
    public val engine: DatabaseEngine = DatabaseEngine.SQLITE,
    @Comment("SQLite only: the database file, inside the plugin's folder.")
    public val file: String = "data.db",
    @Comment("MySQL, MariaDB and PostgreSQL: the host name or address of the database server.")
    public val host: String = "localhost",
    @Comment("The server's port, or null for the engine's default: 3306 for MySQL and MariaDB, 5432 for PostgreSQL.")
    public val port: Int? = null,
    @Comment("The name of the database on the server.")
    public val database: String = "minecraft",
    @Comment("The account the plugin signs in with.")
    public val username: String = "minecraft",
    @Comment("That account's password. Write \${DB_PASSWORD} to read it from an environment variable instead.")
    @Serializable(with = SecretText::class)
    public val password: Secret = Secret(""),
    @Comment(
        "Whether the connection to the server is encrypted: default, disabled, preferred, required, verify-ca or verify-full.",
        "default keeps the driver's own choice; required encrypts without checking the server's certificate;",
        "verify-ca also checks the certificate, and verify-full checks that it names the host. SQLite ignores it.",
    )
    public val tls: DatabaseTls = DatabaseTls.DEFAULT,
    @Comment("The connections the plugin keeps open to the server. SQLite always uses one.")
    public val pool: PoolConfig = PoolConfig(),
) {

    /**
     * The settings for this config, from the first of [drivers] for [engine], with [pool] applied and
     * named [name]. Fails with [SculkFailure.MissingIntegration] when no driver serves [engine], and
     * with [SculkFailure.InvalidInput] for a host, port, database or pool value the engine or the pool
     * would refuse, or a [file] that is not inside [dataFolder].
     */
    public fun toSettings(
        dataFolder: Path,
        vararg drivers: DatabaseDriver,
        name: String = engine.name.lowercase(),
    ): SculkResult<DatabaseSettings> {
        val driver = drivers.firstOrNull { it.engine == engine } ?: return SculkFailure.MissingIntegration(
            "the ${engine.name.lowercase()} driver module",
            hint = "This plugin was built without ${engine.name.lowercase()} support; pick one of " +
                "${drivers.mapNotNull { it.engine?.name?.lowercase() }} as the engine.",
        )
        return driver.configure(this, dataFolder).flatMap { settings -> pool.applyTo(settings, name) }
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
        "DatabaseConfig(engine=$engine, file=$file, host=$host, port=$port, database=$database, username=$username, " +
            "password=$password, pool=$pool, tls=$tls)"

    /** Holds the serializer the serialization plugin generates. */
    @SculkExperimental
    public companion object
}

/** The pool part of [DatabaseConfig]; each value is the [DatabaseSettings] value of the same name. SQLite always uses one connection. */
@SculkExperimental
@Serializable
public class PoolConfig(
    @Comment("The most connections open at once, and so the most queries running at once.")
    public val size: Int = 10,
    @Comment("How long a query waits for a free connection before it fails.")
    @Serializable(with = ReadableDuration::class)
    public val connectionTimeout: Duration = 30.seconds,
    @Comment("How long a connection may sit unused before it is closed.")
    @Serializable(with = ReadableDuration::class)
    public val idleTimeout: Duration = 10.minutes,
    @Comment("How long a connection is kept before it is replaced. Keep it below the server's own idle limit, such as wait_timeout.")
    @Serializable(with = ReadableDuration::class)
    public val maxLifetime: Duration = 30.minutes,
    @Comment("How long one query may run before it is cancelled and fails.")
    @Serializable(with = ReadableDuration::class)
    public val queryTimeout: Duration = 1.minutes,
) {

    internal fun applyTo(settings: DatabaseSettings, name: String): SculkResult<DatabaseSettings> = try {
        SculkResult.success(
            settings.with {
                this.name = name
                maximumPoolSize = size
                connectionTimeout = this@PoolConfig.connectionTimeout
                idleTimeout = this@PoolConfig.idleTimeout
                maxLifetime = this@PoolConfig.maxLifetime
                queryTimeout = this@PoolConfig.queryTimeout
            },
        )
    } catch (refused: IllegalArgumentException) {
        SculkFailure.InvalidInput("database.pool", refused.message ?: "a value the pool accepts", toString())
    }

    override fun toString(): String = "PoolConfig(size=$size, connectionTimeout=$connectionTimeout, idleTimeout=$idleTimeout, " +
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
