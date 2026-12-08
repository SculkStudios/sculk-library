package studio.sculk.data.sqlite

import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.data.DatabaseConfig
import studio.sculk.data.DatabaseDriver
import studio.sculk.data.DatabaseEngine
import studio.sculk.data.DatabaseSettings
import studio.sculk.data.Dialect
import studio.sculk.map
import java.nio.file.Path
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toKotlinDuration

/**
 * SQLite through `org.xerial:sqlite-jdbc`, which Paper provides; Sculk never bundles it.
 *
 * SQLite has one writer, so a database always gets a pool of one connection, whatever the settings
 * ask for. Unless the settings set them, every connection uses a write-ahead log
 * (`journal_mode=WAL`), `synchronous=NORMAL`, enforced foreign keys, transactions that take the
 * write lock when they begin (`transaction_mode=IMMEDIATE`) and a five-second busy timeout, so
 * another process holding the file delays a statement or a transaction instead of failing it.
 */
@SculkExperimental
public object Sqlite : DatabaseDriver {
    override val dialect: Dialect get() = SqliteDialect

    override val driverClassName: String get() = "org.sqlite.JDBC"

    override val library: String get() = "SQLite JDBC (org.xerial:sqlite-jdbc)"

    override fun prepare(settings: DatabaseSettings): DatabaseSettings = settings.with {
        maximumPoolSize = 1
        properties = DEFAULTS + properties
    }

    override val engine: DatabaseEngine get() = DatabaseEngine.SQLITE

    override fun configure(config: DatabaseConfig, dataFolder: Path): SculkResult<DatabaseSettings> = config.fileIn(dataFolder).map(::file)

    /** A database in the file at [path], created when missing; [busyTimeout] is how long a statement waits for a lock. */
    public fun file(path: Path, name: String = "sqlite", busyTimeout: Duration = 5.seconds): DatabaseSettings = DatabaseSettings(
        driver = this,
        url = "jdbc:sqlite:${path.toAbsolutePath()}",
        name = name,
        maximumPoolSize = 1,
        properties = mapOf(BUSY_TIMEOUT to busyTimeout.inWholeMilliseconds.toString()),
    )

    /** [file] with a `java.time.Duration`, for Java, which cannot pass a `kotlin.time.Duration`. */
    @JvmStatic
    public fun file(path: Path, name: String, busyTimeout: java.time.Duration): DatabaseSettings =
        file(path, name, busyTimeout.toKotlinDuration())

    private const val BUSY_TIMEOUT = "busy_timeout"

    // sqlite-jdbc reads pragmas from the connection properties by these names.
    // An IMMEDIATE transaction takes the write lock when it begins, waiting out busy_timeout; a deferred
    // one that read first fails at once when another process wrote meanwhile.
    private val DEFAULTS = mapOf(
        "journal_mode" to "WAL",
        "synchronous" to "NORMAL",
        "foreign_keys" to "true",
        "transaction_mode" to "IMMEDIATE",
        BUSY_TIMEOUT to "5000",
    )
}
