package studio.sculk.scene.packets

import net.kyori.adventure.text.Component
import studio.sculk.SculkResult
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
    private val failed: (Exception) -> Unit,
) {
    private val byId = ConcurrentHashMap<Int, CopyOnWriteArrayList<Entry>>()

    // The texts each viewer waits for, present from the first of them until their thread takes them all in one turn.
    private val waiting = ConcurrentHashMap<UUID, Turn>()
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
        // After that, so no text of this session can start another turn. This one may never come now, and the texts of
        // their next session would wait behind it.
        waiting.remove(viewer)
    }

    /** [viewer] left [world], and their client dropped its displays without a packet that says so. */
    fun leftWorld(viewer: UUID, world: UUID) {
        byId.values.forEach { entries -> entries.forEach { if (it.world == world) it.forget(viewer) } }
    }

    fun close() {
        handles.forEach { it.close() }
        byId.values.flatten().forEach { it.close() }
        byId.clear()
        waiting.clear()
    }

    /**
     * Has [text] sent to what [shown] stands for on [viewer]'s thread, in one turn with everything else waiting for
     * them: a placeholder that every scene shows changes hundreds of displays at once for each viewer.
     */
    private fun enqueue(viewer: UUID, shown: Shown, text: Component) {
        var first: Turn? = null
        waiting.compute(viewer) { _, turn ->
            // Checked in here, so a turn is never started for a session that [left] has already ended.
            if (shown.entry.isShown(viewer, shown)) (turn ?: Turn().also { first = it }).also { it.texts[shown] = text } else turn
        }
        val turn = first ?: return
        try {
            onViewer(
                viewer,
                {
                    waiting.remove(viewer, turn)
                    turn.texts.keys.forEach { it.entry.drop(viewer, it) }
                },
            ) { take(viewer, turn) }
        } catch (refused: Throwable) {
            // Nobody will take this turn, so the next text must start another.
            waiting.remove(viewer, turn)
            throw refused
        }
    }

    private fun take(viewer: UUID, turn: Turn) {
        // Once taken out nothing more is added to it, so what comes from here on, also when this fails, waits for another.
        waiting.remove(viewer, turn)
        val world = worldOf?.invoke(viewer)
        var failure: Exception? = null
        for ((shown, text) in turn.texts) {
            try {
                shown.entry.deliver(viewer, shown, text, world)
            } catch (thrown: Exception) {
                // Thrown once the others were sent, who get no other turn for what they wait for.
                if (failure == null) failure = thrown
            }
        }
        failure?.let { throw it }
    }

    /** The newest text for each display one viewer waits for, as first asked for; filled only inside [waiting]'s `compute`. */
    private class Turn {
        val texts = LinkedHashMap<Shown, Component>()
    }

    // Entity ids are per world from 26.2, so the id of a display may name any other entity in another world.
    private fun find(entityId: Int, viewer: UUID): Entry? {
        val entries = byId[entityId] ?: return null
        if (worldOf == null) return entries.singleOrNull()
        val world = worldOf(viewer) ?: return null
        return entries.firstOrNull { it.world == world }
    }

    /** What one viewer's client has of the entity of [entry]: null text while it renders, and the shared text shows. */
    private class Shown(val entry: Entry) {
        @Volatile var text: Component? = null

        // Whether [text] still has to reach the client in a packet of its own; changes only under this object's lock.
        var unsent = false
        val rendering = AtomicBoolean()

        // The thread inside textFor while it asks for a render: a render run inline there rides on that packet.
        @Volatile var asker: Thread? = null
    }

    private inner class Entry(val world: UUID, val entityId: Int, private val render: (UUID) -> Component) : ViewerText {
        // A viewer is here exactly while their client has the entity.
        private val sent = ConcurrentHashMap<UUID, Shown>()

        @Volatile private var closed = false

        // A view, not a copy: a scene asks for it on every placeholder change, for every text it has.
        override val viewers: Set<UUID> = Collections.unmodifiableSet(sent.keys)

        /** The viewer's text, or null while it renders on their thread; a placeholder may block or touch the world. */
        fun textFor(viewer: UUID): Component? {
            val shown = sent.computeIfAbsent(viewer) { Shown(this) }
            shown.text?.let { return it }
            if (shown.rendering.compareAndSet(false, true)) {
                shown.asker = Thread.currentThread()
                try {
                    onViewer(viewer, { drop(viewer, shown) }) { rendered(viewer, shown) }
                } catch (refused: Throwable) {
                    shown.rendering.set(false)
                    throw refused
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
            } catch (failure: Exception) {
                failed(failure)
                // The shared text stays until the next packet of the display asks again.
                shown.rendering.set(false)
                return
            }
            val rides = shown.asker === Thread.currentThread()
            synchronized(shown) {
                if (shown.text != null) return
                shown.text = text
                shown.unsent = !rides
            }
            if (rides || !isShown(viewer, shown) || departed(viewer, shown, worldOf?.invoke(viewer))) return
            sendText(viewer, shown, text)
        }

        // Silently: this module's own guard would only write the same text again.
        private fun sendText(viewer: UUID, shown: Shown, text: Component) {
            val values = EntityValues.of { set(EntityField.TEXT, text) }
            val sent = packets.send(viewer, EntityMetadata(entityId, values), silently = true)
            if (sent is SculkResult.Success) synchronized(shown) { if (shown.text === text) shown.unsent = false }
        }

        // Changing worlds clears a client's entities without a destroy packet; what it has under this id there is not the display.
        private fun departed(viewer: UUID, shown: Shown, now: UUID?): Boolean {
            if (worldOf == null || now == world) return false
            drop(viewer, shown)
            return true
        }

        fun drop(viewer: UUID, shown: Shown) {
            sent.remove(viewer, shown)
        }

        fun forget(viewer: UUID) {
            sent.remove(viewer)
        }

        /** Whether [shown] is still what [viewer]'s client has: it may have lost the display, and got it anew since. */
        fun isShown(viewer: UUID, shown: Shown): Boolean = !closed && sent[viewer] === shown

        override fun send(viewer: UUID, text: Component) {
            sent[viewer]?.let { enqueue(viewer, it, text) }
        }

        /** Sends [text] to [viewer], who is in the world [now], on their thread. */
        fun deliver(viewer: UUID, shown: Shown, text: Component, now: UUID?) {
            if (!isShown(viewer, shown) || departed(viewer, shown, now)) return
            synchronized(shown) {
                // The same text again is sent only when it did not get through before.
                if (shown.text == text && !shown.unsent) return
                shown.text = text
                shown.unsent = true
            }
            sendText(viewer, shown, text)
        }

        override fun close() {
            if (closed) return
            closed = true
            sent.clear()
            byId.computeIfPresent(entityId) { _, entries -> entries.apply { remove(this@Entry) }.ifEmpty { null } }
        }
    }
}
