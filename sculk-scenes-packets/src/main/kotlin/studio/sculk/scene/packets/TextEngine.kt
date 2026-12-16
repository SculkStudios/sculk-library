package studio.sculk.scene.packets

import net.kyori.adventure.text.Component
import studio.sculk.packet.EntityField
import studio.sculk.packet.EntityMetadata
import studio.sculk.packet.EntityValues
import studio.sculk.packet.GuardFailure
import studio.sculk.packet.PacketHandle
import studio.sculk.packet.PacketPriority
import studio.sculk.packet.PacketType
import studio.sculk.packet.Packets
import studio.sculk.scene.ViewerText
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Runs work for one viewer on that viewer's own thread: at once when the caller owns them, later otherwise. When
 * they left, `never` runs instead, on any thread.
 */
internal typealias ViewerRunner = (viewer: UUID, never: () -> Unit, work: () -> Unit) -> Unit

/**
 * Rewrites the text of attached displays in every metadata packet the server sends, per viewer.
 * Every handler runs on a connection's network thread: the state is concurrent maps and never the world.
 * Texts render on the viewer's own thread through [onViewer], never on a network thread, and are sent from it: only
 * there is the world a viewer is in, which [worldOf] tells, still theirs when the packet leaves. It is null once
 * they left; with none, as in a test, an id two worlds share draws neither.
 */
internal class TextEngine(
    private val packets: Packets,
    private val worldOf: ((UUID) -> UUID?)?,
    private val onViewer: ViewerRunner,
    private val failed: (RuntimeException) -> Unit,
) {
    private val byId = ConcurrentHashMap<Int, CopyOnWriteArrayList<Entry>>()
    private val handles: List<PacketHandle>

    init {
        // Lowest, so another plugin's guard sees the text this viewer gets; a failure passes the packet unchanged.
        val attached = { _: UUID, entityId: Int -> byId.containsKey(entityId) }
        val rewrite = packets.guardEntities(PacketType.ENTITY_METADATA, attached, PacketPriority.LOWEST, GuardFailure.PASS) { event ->
            if (event.cancelled) return@guardEntities
            val entry = find(event.packet.entityId, event.viewer) ?: return@guardEntities
            // Every metadata packet of the entity carries the viewer's text once rendered: the server sends
            // its own only when tracking starts, and adding it to the others costs one component.
            val text = entry.textFor(event.viewer) ?: return@guardEntities
            event.packet = event.packet.copy(values = event.packet.values.with(EntityField.TEXT, text))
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

    /** [viewer] left [world], and their client dropped its displays without a packet that says so. */
    fun leftWorld(viewer: UUID, world: UUID) {
        byId.values.forEach { entries -> entries.forEach { if (it.world == world) it.forget(viewer) } }
    }

    fun close() {
        handles.forEach { it.close() }
        byId.values.flatten().forEach { it.close() }
        byId.clear()
    }

    // Entity ids are per world from 26.2, so the id of a display may name any other entity in another world.
    private fun find(entityId: Int, viewer: UUID): Entry? {
        val entries = byId[entityId] ?: return null
        if (worldOf == null) return entries.singleOrNull()
        val world = worldOf(viewer) ?: return null
        return entries.firstOrNull { it.world == world }
    }

    /** What one viewer's client has of one entity: null text while it renders, and the shared text shows. */
    private class Shown {
        @Volatile var text: Component? = null
        val rendering = AtomicBoolean()

        // The thread inside textFor while it asks for a render: a render run inline there rides on that packet.
        @Volatile var asker: Thread? = null

        // The newest text to send, until the viewer's thread sent it; however many replaced another, one turn waits there.
        val next = AtomicReference<Component?>()
    }

    private inner class Entry(val world: UUID, val entityId: Int, private val render: (UUID) -> Component) : ViewerText {
        // A viewer is here exactly while their client has the entity.
        private val sent = ConcurrentHashMap<UUID, Shown>()

        @Volatile private var closed = false

        // A view, not a copy: a scene asks for it on every placeholder change, for every text it has.
        override val viewers: Set<UUID> = Collections.unmodifiableSet(sent.keys)

        /** The viewer's text, or null while it renders on their thread; a placeholder may block or touch the world. */
        fun textFor(viewer: UUID): Component? {
            val shown = sent.computeIfAbsent(viewer) { Shown() }
            shown.text?.let { return it }
            if (shown.rendering.compareAndSet(false, true)) {
                shown.asker = Thread.currentThread()
                try {
                    onViewer(viewer, { sent.remove(viewer, shown) }) { rendered(viewer, shown) }
                } finally {
                    shown.asker = null
                }
            }
            // A guard called on the viewer's own thread, as ProtocolLib may on Paper, renders at once: this packet carries it.
            return shown.text
        }

        private fun rendered(viewer: UUID, shown: Shown) {
            val text = try {
                render(viewer)
            } catch (failure: RuntimeException) {
                failed(failure)
                // The shared text stays until the next packet of the display asks again.
                shown.rendering.set(false)
                return
            }
            synchronized(shown) {
                if (shown.text != null) return
                shown.text = text
            }
            if (closed || sent[viewer] !== shown || shown.asker === Thread.currentThread() || departed(viewer, shown)) return
            packets.send(viewer, EntityMetadata(entityId, EntityValues.of { set(EntityField.TEXT, text) }), silently = true)
        }

        // Changing worlds clears a client's entities without a destroy packet; what it has under this id there is not the display.
        private fun departed(viewer: UUID, shown: Shown): Boolean {
            if (worldOf == null || worldOf(viewer) == world) return false
            sent.remove(viewer, shown)
            return true
        }

        fun forget(viewer: UUID) {
            sent.remove(viewer)
        }

        override fun send(viewer: UUID, text: Component) {
            if (closed) return
            val shown = sent[viewer] ?: return
            if (shown.next.getAndSet(text) == null) onViewer(viewer, { sent.remove(viewer, shown) }) { sendNext(viewer, shown) }
        }

        private fun sendNext(viewer: UUID, shown: Shown) {
            val text = shown.next.getAndSet(null) ?: return
            // Their client may have lost the display meanwhile, and what it has under this id since is not it.
            if (closed || sent[viewer] !== shown || departed(viewer, shown)) return
            val changed = synchronized(shown) {
                (shown.text != text).also { shown.text = text }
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
