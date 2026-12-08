package docs.pages.migrate_scheduling

import docs.given.unreachable
import kotlinx.coroutines.launch
import org.bukkit.Location
import org.bukkit.Material
import studio.sculk.execution.EntityResult
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.withGlobal
import studio.sculk.paper.withEntity
import java.util.UUID

internal interface Database {
    fun load(id: UUID): String
}

internal val database: Database get() = unreachable()

/** The text loaded for the player, as in the first example. */
internal val data: String get() = unreachable()

internal val destination: Location get() = unreachable()

internal fun autosave(): Unit = unreachable()
