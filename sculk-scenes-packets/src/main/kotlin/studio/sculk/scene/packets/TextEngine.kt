package studio.sculk.scene.packets

import net.kyori.adventure.text.Component
import studio.sculk.packet.DestroyEntities
import studio.sculk.packet.EntityField
import studio.sculk.packet.EntityMetadata
import studio.sculk.packet.EntityValues
import studio.sculk.packet.GuardFailure
import studio.sculk.packet.PacketHandle
import studio.sculk.packet.PacketPriority
import studio.sculk.packet.PacketType
import studio.sculk.packet.Packets
import studio.sculk.scene.ViewerText
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Rewrites the text of attached displays in every metadata packet the server sends, per viewer.
 * Every handler runs on a connection's network thread: the state is concurrent maps and never the world.
 */
internal class TextEngine(private val packets: Packets, private val worldOf: (UUID) -> UUID?) {
    private val byId = ConcurrentHashMap<Int, CopyOnWriteArrayList<Entry>>()
    private val handles: List<PacketHandle>

    init {
        // Lowest, so another plugin's guard sees the text this viewer gets; a failure passes the packet unchanged.
        val rewrite = packets.guard(PacketType.ENTITY_METADATA, PacketPriority.LOWEST, GuardFailure.PASS) { event ->
            if (event.cancelled) return@guard
            val entry = find(event.packet.entityId, event.viewer) ?: return@guard
            // Every metadata packet of the entity carries the viewer's text: the server sends its own
            // only when tracking starts, and adding it to the others costs one component.
            event.packet = event.packet.copy(values = event.packet.values.with(EntityField.TEXT, entry.textFor(event.viewer)))
        }
        val destroyed = packets.observe(PacketType.DESTROY_ENTITIES) { event ->
            if (event.cancelled) return@observe
            event.packet.entityIds.forEach { id -> byId[id]?.forEach { it.forget(event.viewer) } }
        }
        handles = listOf(rewrite, destroyed)
    }

    fun attach(world: UUID, entityId: Int, render: (UUID) -> Component): ViewerText {
        val entry = Entry(world, entityId, render)
        byId.compute(entityId) { _, entries -> (entries ?: CopyOnWriteArrayList()).apply { add(entry) } }
        return entry
    }

    fun left(viewer: UUID) {
        byId.values.forEach { entries -> entries.forEach { it.forget(viewer) } }
    }

    fun close() {
        handles.forEach { it.close() }
        byId.values.flatten().forEach { it.close() }
        byId.clear()
    }

    // Entity ids are per world from 26.2, so one id may name a display in each of two worlds.
    private fun find(entityId: Int, viewer: UUID): Entry? {
        val entries = byId[entityId] ?: return null
        if (entries.size <= 1) return entries.firstOrNull()
        val world = worldOf(viewer) ?: return null
        return entries.firstOrNull { it.world == world }
    }

    private inner class Entry(val world: UUID, val entityId: Int, private val render: (UUID) -> Component) : ViewerText {
        // What each viewer's client was last given; a viewer is here exactly while their client has the entity.
        private val sent = ConcurrentHashMap<UUID, Component>()

        @Volatile private var closed = false

        override val viewers: Set<UUID> get() = sent.keys.toSet()

        fun textFor(viewer: UUID): Component = sent.computeIfAbsent(viewer, render)

        fun forget(viewer: UUID) {
            sent.remove(viewer)
        }

        override fun send(viewer: UUID, text: Component) {
            if (closed) return
            var changed = false
            sent.computeIfPresent(viewer) { _, before ->
                changed = before != text
                text
            }
            // Silently: this module's own guard would only write the same text again.
            if (changed) packets.send(viewer, EntityMetadata(entityId, EntityValues.of { set(EntityField.TEXT, text) }), silently = true)
        }

        override fun close() {
            if (closed) return
            closed = true
            sent.clear()
            byId.computeIfPresent(entityId) { _, entries -> entries.apply { remove(this@Entry) }.ifEmpty { null } }
        }
    }
}
