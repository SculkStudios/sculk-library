package studio.sculk.data

import studio.sculk.data.sqlite.Sqlite
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.nio.file.Path
import java.sql.Connection
import java.sql.Driver
import java.sql.DriverPropertyInfo
import java.sql.PreparedStatement
import java.util.Properties
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.logging.Logger

/** SQLite behind a driver that records the thread every statement is prepared on. */
object RecordingSqlite : DatabaseDriver {
    val threads: ConcurrentLinkedQueue<String> = ConcurrentLinkedQueue()

    /** Runs on the statement's thread before each statement is prepared; a test uses it to hold one mid-flight. */
    @Volatile
    var beforeStatement: (() -> Unit)? = null

    /**
     * Run on the connection's thread before and after each call on a connection, given the method's name,
     * `setAutoCommit` with its argument; throwing from one fails the call as the driver would.
     */
    @Volatile
    var beforeCall: ((String) -> Unit)? = null

    @Volatile
    var afterCall: ((String) -> Unit)? = null

    /** The query timeout, in seconds, of every prepared statement when it is executed. */
    val queryTimeouts: ConcurrentLinkedQueue<Int> = ConcurrentLinkedQueue()

    override val dialect: Dialect get() = Sqlite.dialect

    override val driverClassName: String get() = RecordingDriver::class.java.name

    override val library: String get() = "recording SQLite"

    override fun prepare(settings: DatabaseSettings): DatabaseSettings = Sqlite.prepare(settings)

    fun file(path: Path): DatabaseSettings = Sqlite.file(path).with {
        driver = RecordingSqlite
        url = "jdbc:recording:${path.toAbsolutePath()}"
    }
}

class RecordingDriver : Driver {
    private val sqlite = Class.forName("org.sqlite.JDBC").getDeclaredConstructor().newInstance() as Driver

    override fun connect(url: String, info: Properties): Connection? {
        if (!acceptsURL(url)) return null
        val connection = sqlite.connect("jdbc:sqlite:" + url.removePrefix(PREFIX), info) ?: return null
        return Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Connection::class.java)) { _, method, args ->
            if (method.name == "prepareStatement" ||
                method.name == "createStatement"
            ) {
                RecordingSqlite.threads += Thread.currentThread().name
                RecordingSqlite.beforeStatement?.invoke()
            }
            val call = if (method.name == "setAutoCommit") "setAutoCommit(${args?.single()})" else method.name
            RecordingSqlite.beforeCall?.invoke(call)
            val result = invoke(connection, method, args)
            RecordingSqlite.afterCall?.invoke(call)
            if (result is PreparedStatement) recording(result) else result
        } as Connection
    }

    private fun recording(statement: PreparedStatement): PreparedStatement =
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(PreparedStatement::class.java)) { _, method, args ->
            if (method.name.startsWith("execute")) RecordingSqlite.queryTimeouts += statement.queryTimeout
            invoke(statement, method, args)
        } as PreparedStatement

    private fun invoke(target: Any, method: Method, args: Array<Any?>?): Any? = try {
        method.invoke(target, *(args ?: emptyArray()))
    } catch (error: InvocationTargetException) {
        throw error.targetException
    }

    override fun acceptsURL(url: String): Boolean = url.startsWith(PREFIX)

    override fun getPropertyInfo(url: String, info: Properties): Array<DriverPropertyInfo> = emptyArray()

    override fun getMajorVersion(): Int = 1

    override fun getMinorVersion(): Int = 0

    override fun jdbcCompliant(): Boolean = false

    override fun getParentLogger(): Logger = Logger.getLogger("recording")

    private companion object {
        const val PREFIX = "jdbc:recording:"
    }
}
