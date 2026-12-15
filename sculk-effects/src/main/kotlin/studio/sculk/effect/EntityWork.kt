package studio.sculk.effect

import org.bukkit.entity.Entity
import org.bukkit.plugin.Plugin
import studio.sculk.annotation.SculkInternal
import studio.sculk.execution.EntityGoneException
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkScope
import studio.sculk.paper.OwnerTasks
import studio.sculk.paper.ref
import java.util.logging.Level

/** Reaches entities on their own threads for effects that keep state per entity, while [scope] is open and as it closes. */
@OptIn(SculkInternal::class)
internal class EntityWork(val plugin: Plugin, val scope: SculkScope, private val tasks: OwnerTasks) {
    /**
     * Runs [work] on [entity]'s thread soon, unless the scope is closing; a closing scope has already
     * put everything back. When the entity has left the world for good, [gone] runs instead, on any
     * thread, and must not touch the entity.
     */
    fun onEntity(entity: Entity, gone: () -> Unit = {}, work: () -> Unit) {
        if (scope.isClosed) return
        try {
            scope.launch(scope.execution.dispatcher(ExecutionContext.Entity(entity.ref))) { work() }
                .invokeOnCompletion { cause -> if (cause is EntityGoneException) gone() }
        } catch (_: IllegalStateException) {
            // The scope closed in between; everything was put back.
        }
    }

    /** Runs [work] for [entity] while the scope closes, on its owner or here at shutdown (THREADING.md rule 8). */
    fun finallyOn(entity: Entity, work: () -> Unit) {
        try {
            tasks.onEntity(entity, action = work)
        } catch (failure: RuntimeException) {
            plugin.logger.log(Level.WARNING, "Sculk effects could not restore ${entity.uniqueId} while closing", failure)
        }
    }
}
