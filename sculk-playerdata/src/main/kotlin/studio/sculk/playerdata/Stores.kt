package studio.sculk.playerdata

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.data.Database
import studio.sculk.data.Id
import studio.sculk.data.Repository
import studio.sculk.flatMap
import studio.sculk.map
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.UUID

@Serializable
internal class StoredProfile(
    @Id @SerialName("player_id") val playerId: String,
    @SerialName("profile_json") val profileJson: String,
    @SerialName("saved_at") val savedAt: Long,
)

internal class SqlPlayerStore<T : Any>(private val rows: Repository<StoredProfile, String>, private val codec: PlayerCodec<T>) :
    PlayerStore<T> {
    override suspend fun load(playerId: UUID): SculkResult<T?> = rows.findById(playerId.toString()).flatMap { row ->
        if (row == null) SculkResult.success(null) else codec.decode(row.profileJson)
    }

    override suspend fun save(playerId: UUID, profile: T): SculkResult<Unit> = codec.encode(profile).flatMap { text ->
        // A UTF-16 unit is at most three UTF-8 bytes, so short text needs no count.
        val bytes = if (text.length * 3 > PlayerStore.MAX_SQL_PROFILE_BYTES) text.toByteArray(Charsets.UTF_8).size else 0
        if (bytes > PlayerStore.MAX_SQL_PROFILE_BYTES) {
            SculkFailure.InvalidInput(
                "profile of $playerId in ${rows.table}",
                "at most ${PlayerStore.MAX_SQL_PROFILE_BYTES} bytes",
                "$bytes bytes",
                "Keep large or growing data, such as a history, in a table of its own.",
            )
        } else {
            rows.upsert(StoredProfile(playerId.toString(), text, System.currentTimeMillis()))
        }
    }

    companion object {
        suspend fun <T : Any> open(database: Database, table: String, codec: PlayerCodec<T>): SculkResult<PlayerStore<T>> =
            database.repository(StoredProfile.serializer(), String.serializer(), table).map { SqlPlayerStore(it, codec) }
    }
}

internal class RowPlayerStore<T : Any, K : Any>(
    private val repository: Repository<T, K>,
    private val key: (UUID) -> K,
    private val keyOf: (T) -> K,
) : PlayerStore<T> {
    override suspend fun load(playerId: UUID): SculkResult<T?> = repository.findById(key(playerId))

    override suspend fun save(playerId: UUID, profile: T): SculkResult<Unit> {
        val expected = key(playerId)
        val held = keyOf(profile)
        if (held != expected) {
            return SculkFailure.InvalidInput(
                "profile of $playerId in ${repository.table}",
                "the key $expected",
                held.toString(),
                "The default and every update must keep the player's own key in the profile.",
            )
        }
        return repository.upsert(profile)
    }
}

internal class FilePlayerStore<T : Any>(private val directory: Path, private val codec: PlayerCodec<T>, private val extension: String) :
    PlayerStore<T> {
    init {
        require(extension.isNotEmpty() && extension.all { it.isLetterOrDigit() }) {
            "A file extension is letters and digits, not '$extension'."
        }
    }

    override suspend fun load(playerId: UUID): SculkResult<T?> {
        val file = fileOf(playerId)
        val text = try {
            runInterruptible(Dispatchers.IO) { Files.readString(file) }
        } catch (_: NoSuchFileException) {
            return SculkResult.success(null)
        } catch (failure: IOException) {
            return SculkFailure.OperationFailed("read $file", failure)
        }
        return codec.decode(text)
    }

    override suspend fun save(playerId: UUID, profile: T): SculkResult<Unit> = codec.encode(profile).flatMap { text ->
        val file = fileOf(playerId)
        try {
            runInterruptible(Dispatchers.IO) { replace(file, text.toByteArray(Charsets.UTF_8)) }
            SculkResult.ok()
        } catch (failure: IOException) {
            SculkFailure.OperationFailed("write $file", failure)
        }
    }

    private fun fileOf(playerId: UUID): Path = directory.resolve("$playerId.$extension")

    private fun replace(file: Path, bytes: ByteArray) {
        Files.createDirectories(directory)
        val temporary = file.resolveSibling("${file.fileName}.tmp")
        val options = arrayOf(StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)
        FileChannel.open(temporary, *options).use { channel ->
            val buffer = ByteBuffer.wrap(bytes)
            while (buffer.hasRemaining()) channel.write(buffer)
            channel.force(true)
        }
        try {
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
