package studio.sculk.effect

import com.destroystokyo.paper.event.entity.EntityRemoveFromWorldEvent
import org.bukkit.Location
import org.bukkit.NamespacedKey
import org.bukkit.entity.Firework
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.persistence.PersistentDataType
import studio.sculk.paper.regionContext
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * The fireworks of one [PaperEffects]. Each is marked in its data, so the damage of its burst is
 * cancelled by whichever region thread the burst hurts on, and is never saved, so none outlives a restart.
 */
internal class PaperFireworks(private val effects: PaperEffects) {
    val marker = NamespacedKey(effects.plugin, "harmless_firework")
    private val flying = ConcurrentHashMap<UUID, PaperFirework>()

    fun start(spec: FireworkSpec, at: Location, burst: Boolean): EffectHandle {
        val firework = PaperFirework(this, spec, at.clone(), burst)
        try {
            effects.scope.launch(effects.scope.execution.dispatcher(firework.at.regionContext())) { firework.spawn() }
        } catch (closed: IllegalStateException) {
            firework.close()
            throw IllegalStateException("Effects cannot launch a firework once their scope has closed.", closed)
        }
        return firework
    }

    // Runs on the hurt entity's thread, which owns the firework too: a burst only reaches entities beside it.
    fun onDamage(event: EntityDamageByEntityEvent) {
        val firework = event.damager as? Firework ?: return
        if (firework.persistentDataContainer.has(marker, PersistentDataType.BYTE)) event.isCancelled = true
    }

    fun onRemoved(event: EntityRemoveFromWorldEvent) {
        if (event.entity !is Firework || flying.isEmpty()) return
        flying.remove(event.entity.uniqueId)?.ended()
    }

    fun flying(id: UUID, firework: PaperFirework) {
        flying[id] = firework
    }

    fun landed(id: UUID) {
        flying.remove(id)
    }

    fun closeAll() {
        flying.values.toList().forEach(PaperFirework::removeNow)
        flying.clear()
    }

    fun finallyOn(firework: Firework, work: () -> Unit) = effects.entities.finallyOn(firework, work)

    fun onEntity(firework: Firework, work: () -> Unit) = effects.entities.onEntity(firework, work = work)

    fun loaded(at: Location): Boolean = effects.locate(Origin.At(at)) != null
}

/** One firework, from the tick it is spawned until it bursts, is removed or its scope closes. */
internal class PaperFirework(
    private val owner: PaperFireworks,
    private val spec: FireworkSpec,
    val at: Location,
    private val burst: Boolean,
) : EffectHandle {
    @Volatile private var running = true

    @Volatile private var entity: Firework? = null

    override val isRunning: Boolean get() = running

    /** On the region owning [at]: spawns it marked, so no tick passes in which it could hurt anyone. */
    fun spawn() {
        val world = at.world
        if (!running || world == null || !owner.loaded(at)) {
            running = false
            return
        }
        val spawned = world.spawn(at, Firework::class.java) { firework ->
            firework.persistentDataContainer.set(owner.marker, PersistentDataType.BYTE, 1)
            firework.isPersistent = false
            firework.fireworkMeta = spec.applyTo(firework.fireworkMeta)
        }
        entity = spawned
        owner.flying(spawned.uniqueId, this)
        // Closed while it was being spawned: close() found no entity to remove yet.
        if (!running) {
            owner.landed(spawned.uniqueId)
            spawned.remove()
            return
        }
        if (burst) spawned.detonate()
    }

    fun ended() {
        running = false
        entity = null
    }

    /** While the scope closes: removes it on its own thread, or here at shutdown. */
    fun removeNow() {
        running = false
        val firework = entity ?: return
        entity = null
        owner.finallyOn(firework) { if (firework.isValid) firework.remove() }
    }

    override fun close() {
        if (!running) return
        running = false
        val firework = entity ?: return
        entity = null
        owner.landed(firework.uniqueId)
        owner.onEntity(firework) { if (firework.isValid) firework.remove() }
    }

    override fun toString(): String = "Firework($spec at ${at.x}, ${at.y}, ${at.z})"
}
