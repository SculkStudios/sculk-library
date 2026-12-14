package studio.sculk.playerdata

import kotlinx.serialization.KSerializer
import kotlinx.serialization.serializer
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.data.Database
import studio.sculk.data.Repository
import java.nio.file.Path
import java.util.UUID

/**
 * Where profiles of type [T] are kept between sessions, one per player.
 *
 * [PlayerData] is the only caller a store needs for its players: it never loads or saves one player
 * twice at once, and waits for each save to return before the next, so a store needs no per-player
 * locking. It calls for different players concurrently, from any context. A store bounds its own
 * calls (a database by its query timeout); a save that never returns holds that player's later saves.
 * Anything else writing the same profiles, such as a web panel, is overwritten by the next save.
 */
@SculkExperimental
public interface PlayerStore<T : Any> {
    /** The profile saved for [playerId], or null when there is none. Fails when it cannot be read or decoded. */
    public suspend fun load(playerId: UUID): SculkResult<T?>

    /** Replaces the profile saved for [playerId] with [profile]. */
    public suspend fun save(playerId: UUID, profile: T): SculkResult<Unit>

    @SculkExperimental
    public companion object {
        /** The most bytes a profile in [sql] may encode to: what a MySQL or MariaDB `TEXT` column holds. */
        public const val MAX_SQL_PROFILE_BYTES: Int = 65_535

        /**
         * One row per player in [table] of [database], the profile as [codec] text: columns `player_id`
         * (the UUID, the key), `profile_json` and `saved_at` (epoch milliseconds of the last save). The
         * table is created when missing. A profile of any shape fits, nested lists and maps included, and
         * a property added with a default needs no migration; the columns cannot be queried by profile
         * field, so for a leaderboard use [rows] or a table of your own. A profile that encodes to more
         * than [MAX_SQL_PROFILE_BYTES] fails to save, on every engine alike.
         *
         * Fails as [Database.repository] does when the table cannot be read or created.
         */
        public suspend fun <T : Any> sql(database: Database, table: String, codec: PlayerCodec<T>): SculkResult<PlayerStore<T>> =
            SqlPlayerStore.open(database, table, codec)

        /**
         * One row per player in [repository], the profile's own properties as columns, so they can be
         * queried. [key] gives a player's row key and [keyOf] the key a profile holds; a save whose
         * profile holds another player's key fails rather than writing that player's row. The profile
         * is flat, as every repository entity is, and the default must give a new player's profile their
         * key: `PlayerStore.rows(accounts, key = UUID::toString, keyOf = Account::uuid)`.
         */
        public fun <T : Any, K : Any> rows(repository: Repository<T, K>, key: (UUID) -> K, keyOf: (T) -> K): PlayerStore<T> =
            RowPlayerStore(repository, key, keyOf)

        /**
         * [rows] over [repository] of [database], the database it was opened on, whose entity [entity]
         * and key [id] serialise. Knowing its database, the store can keep [PlayerHandoff] leases beside
         * its table and keep [counters]: `Long` columns that [PlayerData.increment] adds to in the
         * database and a save writes as changes, so an increment made anywhere is never undone. The
         * reified overload passes the serializers for you.
         *
         * Throws [IllegalArgumentException] when a counter's column is not a `Long` property of [entity]
         * that cannot be null, or two counters name one column.
         */
        public fun <T : Any, K : Any> rows(
            database: Database,
            repository: Repository<T, K>,
            entity: KSerializer<T>,
            id: KSerializer<K>,
            key: (UUID) -> K,
            keyOf: (T) -> K,
            counters: List<PlayerCounter<T>> = emptyList(),
        ): PlayerStore<T> = RowPlayerStore.counting(database, repository, entity, id, key, keyOf, counters)

        /**
         * One file per player in [directory], `<uuid>.<extension>`, holding [codec] text; the directory is
         * created on the first save. Each save writes a temporary file, flushes it to disk and moves it
         * over the old one, so a crash leaves the old profile or the new one, never half of either. For a
         * small server; with many players or several servers, use [sql].
         */
        public fun <T : Any> files(directory: Path, codec: PlayerCodec<T>, extension: String = "json"): PlayerStore<T> =
            FilePlayerStore(directory, codec, extension)
    }
}

/** [PlayerStore.sql] with [PlayerCodec.json] for [T]. */
@SculkExperimental
public suspend inline fun <reified T : Any> PlayerStore.Companion.sql(database: Database, table: String): SculkResult<PlayerStore<T>> =
    sql(database, table, PlayerCodec.json(serializer<T>()))

/**
 * [PlayerStore.rows] over [repository] of [database], with the serializers of [T] and [K]:
 * `PlayerStore.rows(database, voters, key = UUID::toString, keyOf = Voter::uuid, counters = listOf(votes))`.
 */
@SculkExperimental
public inline fun <reified T : Any, reified K : Any> PlayerStore.Companion.rows(
    database: Database,
    repository: Repository<T, K>,
    noinline key: (UUID) -> K,
    noinline keyOf: (T) -> K,
    counters: List<PlayerCounter<T>> = emptyList(),
): PlayerStore<T> = rows(database, repository, serializer<T>(), serializer<K>(), key, keyOf, counters)

/** [PlayerStore.files] with [PlayerCodec.json] for [T], in `<uuid>.json` files. */
@SculkExperimental
public inline fun <reified T : Any> PlayerStore.Companion.files(directory: Path): PlayerStore<T> =
    files(directory, PlayerCodec.json(serializer<T>()))
