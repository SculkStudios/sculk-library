package studio.sculk.scene

import org.bukkit.Location
import org.bukkit.entity.Entity
import org.bukkit.entity.Player
import studio.sculk.paper.withEntity
import java.util.UUID

/** Where a scene's entities stand and who sees them: pure placement and the per-viewer show and hide. */
internal object ScenePlacement {
    fun at(location: Location, offset: Vec3): Location = location.clone().add(offset.x.toDouble(), offset.y.toDouble(), offset.z.toDouble())

    fun chunkOf(location: Location?): ChunkKey? {
        if (location == null || !location.isWorldLoaded) return null
        val world = location.world ?: return null
        return ChunkKey(world.uid, location.blockX shr 4, location.blockZ shr 4)
    }

    fun step(last: Location?, next: Location): SceneRules.Step {
        if (last == null || !last.isWorldLoaded || !next.isWorldLoaded) return SceneRules.Step.RESPAWN
        val sameWorld = last.world == next.world
        return SceneRules.step(sameWorld, if (sameWorld) last.distanceSquared(next) else 0.0)
    }

    /** For each of [players], the entities among [among] to show or hide for them under [applied]. */
    fun views(players: Collection<UUID>, among: Collection<SceneSlot>, applied: Viewers): Map<UUID, List<Pair<Entity, Boolean>>> {
        val views = HashMap<UUID, MutableList<Pair<Entity, Boolean>>>()
        for (slot in among) {
            val entity = slot.entity ?: continue
            val owner = slot.key.viewer
            if (owner != null) {
                if (owner in players) views.getOrPut(owner) { ArrayList() } += entity to true
                continue
            }
            players.forEach { views.getOrPut(it) { ArrayList() } += entity to applied.sees(it) }
        }
        return views
    }

    // Paper keeps who sees what on the viewer, so the viewer's own thread changes it.
    suspend fun apply(scenes: PaperScenes, views: Map<UUID, List<Pair<Entity, Boolean>>>) {
        for ((viewer, entities) in views) {
            val player: Player = scenes.player(viewer) ?: continue
            withEntity(player) {
                entities.forEach { (entity, show) ->
                    if (show) player.showEntity(scenes.plugin, entity) else player.hideEntity(scenes.plugin, entity)
                }
            }
        }
    }
}
