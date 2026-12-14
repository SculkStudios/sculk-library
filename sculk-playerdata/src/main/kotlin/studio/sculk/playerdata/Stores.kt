package studio.sculk.playerdata

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.PrimitiveKind
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkInternal
import studio.sculk.data.Database
import studio.sculk.data.DatabaseFailure
import studio.sculk.data.Field
import studio.sculk.data.Id
import studio.sculk.data.Repository
import studio.sculk.flatMap
import studio.sculk.getOrThrow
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

internal class SqlPlayerStore<T : Any>(
    override val database: Database,
    private val rows: Repository<StoredProfile, String>,
    private val codec: PlayerCodec<T>,
) : PlayerStore<T>,
    SqlBacked {
    override val table: String get() = rows.table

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
            database.repository(StoredProfile.serializer(), String.serializer(), table).map { SqlPlayerStore(database, it, codec) }
    }
}

/** A store that keeps [PlayerCounter]s, so a save applies changes to them rather than values, and increments go straight to the store. */
@SculkInternal
public interface CountingStore<T : Any> {
    /** The counters the store keeps. */
    public val counters: List<PlayerCounter<T>>

    /**
     * Writes [profile] for [playerId], each counter as its change from [base], the profile last read or
     * written; returns the profile as stored, counters included.
     */
    public suspend fun saveCounted(playerId: UUID, profile: T, base: T): SculkResult<T>

    /** Adds [by] to [counter] of [playerId]'s stored profile; false when there is none. */
    public suspend fun add(playerId: UUID, counter: PlayerCounter<T>, by: Long): SculkResult<Boolean>

    /** Stores [profile] for [playerId] unless one is stored; false when one was. */
    public suspend fun create(playerId: UUID, profile: T): SculkResult<Boolean>
}

internal class RowPlayerStore<T : Any, K : Any>(
    private val repository: Repository<T, K>,
    private val key: (UUID) -> K,
    private val keyOf: (T) -> K,
    override val database: Database? = null,
    private val keyField: Field<K>? = null,
    override val counters: List<PlayerCounter<T>> = emptyList(),
) : PlayerStore<T>,
    SqlBacked,
    CountingStore<T> {
    override val table: String get() = repository.table

    override suspend fun load(playerId: UUID): SculkResult<T?> = repository.findById(key(playerId))

    override suspend fun save(playerId: UUID, profile: T): SculkResult<Unit> = checkKey(playerId, profile) ?: repository.upsert(profile)

    override suspend fun saveCounted(playerId: UUID, profile: T, base: T): SculkResult<T> {
        checkKey(playerId, profile)?.let { return it }
        val database = checkNotNull(database) { "Counters need the store's database." }
        val where = checkNotNull(keyField) { "Counters need the key column." } eq key(playerId)
        repeat(ATTEMPTS) {
            // The first update locks the row, so the counters read next stay current until the upsert commits.
            val written = database.transaction {
                val exists = counters.all { counter ->
                    repository.update(where, counter.field plus counter.get(profile) - counter.get(base)).getOrThrow() > 0
                }
                val stored = if (exists) repository.findById(key(playerId)).getOrThrow() else null
                if (stored == null) {
                    repository.insert(profile).getOrThrow()
                    profile
                } else {
                    counters.fold(profile) { merged, counter -> counter.set(merged, counter.get(stored)) }
                        .also { repository.upsert(it).getOrThrow() }
                }
            }
            // Another writer created the row first; the next pass adds to it.
            if (written !is DatabaseFailure.ConstraintViolated) return written
        }
        return SculkFailure.OperationFailed(
            "save the profile of $playerId in $table",
            IllegalStateException("its row kept being created by another writer"),
        )
    }

    override suspend fun add(playerId: UUID, counter: PlayerCounter<T>, by: Long): SculkResult<Boolean> {
        val where = checkNotNull(keyField) { "Counters need the key column." } eq key(playerId)
        return repository.update(where, counter.field plus by).map { it > 0 }
    }

    override suspend fun create(playerId: UUID, profile: T): SculkResult<Boolean> {
        checkKey(playerId, profile)?.let { return it }
        return when (val inserted = repository.insert(profile)) {
            is SculkResult.Success -> SculkResult.success(true)
            is DatabaseFailure.ConstraintViolated -> SculkResult.success(false)
            is SculkFailure -> inserted
        }
    }

    private fun checkKey(playerId: UUID, profile: T): SculkFailure? {
        val expected = key(playerId)
        val held = keyOf(profile)
        if (held == expected) return null
        return SculkFailure.InvalidInput(
            "profile of $playerId in ${repository.table}",
            "the key $expected",
            held.toString(),
            "The default and every update must keep the player's own key in the profile.",
        )
    }

    companion object {
        private const val ATTEMPTS = 3

        /** The store over [repository] of [database], with [counters] checked against [entity]'s columns. */
        fun <T : Any, K : Any> counting(
            database: Database,
            repository: Repository<T, K>,
            entity: KSerializer<T>,
            id: KSerializer<K>,
            key: (UUID) -> K,
            keyOf: (T) -> K,
            counters: List<PlayerCounter<T>>,
        ): RowPlayerStore<T, K> {
            val descriptor = entity.descriptor
            val columns = (0 until descriptor.elementsCount).associateBy(descriptor::getElementName)
            val keyColumn = columns.values.firstOrNull { index -> descriptor.getElementAnnotations(index).any { it is Id } }
            requireNotNull(keyColumn) {
                "${descriptor.serialName} has no @Id property; it is not the entity of a repository."
            }
            for (counter in counters) {
                val index = requireNotNull(columns[counter.column]) {
                    "${descriptor.serialName} has no column '${counter.column}' for $counter."
                }
                val element = descriptor.getElementDescriptor(index)
                require(element.kind == PrimitiveKind.LONG && !element.isNullable) {
                    "$counter is the column '${counter.column}', which is not a Long that cannot be null."
                }
            }
            require(counters.map { it.column }.toSet().size == counters.size) { "Two counters name the same column." }
            return RowPlayerStore(repository, key, keyOf, database, Field(descriptor.getElementName(keyColumn), id), counters.toList())
        }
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
