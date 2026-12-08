package studio.sculk.data.engines

import org.testcontainers.mariadb.MariaDBContainer
import org.testcontainers.mysql.MySQLContainer
import org.testcontainers.postgresql.PostgreSQLContainer
import studio.sculk.Secret
import studio.sculk.data.DatabaseSettings
import studio.sculk.data.mariadb.MariaDb
import studio.sculk.data.mysql.MySql
import studio.sculk.data.postgres.Postgres
import studio.sculk.data.sqlite.Sqlite
import studio.sculk.getOrThrow
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.deleteRecursively

// Images are pinned to a release line; the oldest engine versions Sculk supports are stated in the dialects.

class SqliteTest : EngineContract() {
    private val directory: Path = Files.createTempDirectory("sculk-sqlite")

    override fun start(): DatabaseSettings = Sqlite.file(directory.resolve("engine.db"))

    @OptIn(kotlin.io.path.ExperimentalPathApi::class)
    override fun stop() = directory.deleteRecursively()
}

class MySqlTest : EngineContract() {
    private val container = MySQLContainer("mysql:8.4")

    override fun start(): DatabaseSettings {
        container.start()
        return MySql.server(
            container.host,
            container.databaseName,
            container.username,
            Secret(container.password),
            port = container.getMappedPort(MYSQL_PORT),
            maximumPoolSize = 4,
        ).getOrThrow()
    }

    override fun stop() = container.stop()
}

class MariaDbTest : EngineContract() {
    private val container = MariaDBContainer("mariadb:11.8")

    override fun start(): DatabaseSettings {
        container.start()
        return MariaDb.server(
            container.host,
            container.databaseName,
            container.username,
            Secret(container.password),
            port = container.getMappedPort(MYSQL_PORT),
            maximumPoolSize = 4,
        ).getOrThrow()
    }

    override fun stop() = container.stop()
}

class PostgresTest : EngineContract() {
    private val container = PostgreSQLContainer("postgres:18.6-alpine")

    override fun start(): DatabaseSettings {
        container.start()
        return Postgres.server(
            container.host,
            container.databaseName,
            container.username,
            Secret(container.password),
            port = container.getMappedPort(POSTGRES_PORT),
            maximumPoolSize = 4,
        ).getOrThrow()
    }

    override fun stop() = container.stop()
}

private const val MYSQL_PORT = 3306
private const val POSTGRES_PORT = 5432
