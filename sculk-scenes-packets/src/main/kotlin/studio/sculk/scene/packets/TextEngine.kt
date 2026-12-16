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
import studio.sculk.scene.RenderedText
import studio.sculk.scene.ViewerText
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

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
 *
 * All that is known of a client belongs to its [Session]: which displays it has, the text of each and what still
 * waits for its thread, which one turn at a time works through. What belongs to a session that ended does nothing.
 */
internal class TextEngine(
    private val packets: Packets,
    private val worldOf: ((UUID) -> UUID?)?,
    private val onViewer: ViewerRunner,
    private val failed: (Exception) -> Unit,
) {
    private val byId = ConcurrentHashMap<Int, CopyOnWriteArrayList<Entry>>()
    private val sessions = ConcurrentHashMap<UUID, Session>()

    // Numbers every text as its render begins, so one that took long never replaces one that began, and read, later.
    private val renders = AtomicLong()
    private val handles: List<PacketHandle>

    init {
        // Lowest, so another plugin's guard sees the text this viewer gets; a failure passes the packet unchanged.
        val attached = { _: UUID, entityId: Int -> byId.containsKey(entityId) }
        val rewrite = packets.guardEntities(PacketType.ENTITY_METADATA, attached, PacketPriority.LOWEST, GuardFailure.PASS) { event ->
            if (event.cancelled) return@guardEntities
            // Before anything else is looked up: if the viewer leaves from here on, this packet was for a client that is gone.
            val session = sessions.computeIfAbsent(event.viewer, ::Session)
            val entry = find(event.packet.entityId, session) ?: return@guardEntities
            // Every metadata packet of the entity carries the viewer's text once rendered: the server sends
            // its own only when tracking starts, and adding it to the others costs one component.
            val text = entry.textFor(session) ?: return@guardEntities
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
        sessions[viewer]?.let(::end)
    }

    /** [viewer] left [world], and their client dropped its displays without a packet that says so. */
    fun leftWorld(viewer: UUID, world: UUID) {
        byId.values.forEach { entries -> entries.forEach { if (it.world == world) it.forget(viewer) } }
    }

    fun close() {
        handles.forEach { it.close() }
        byId.values.flatten().forEach { it.close() }
        byId.clear()
        sessions.values.forEach(::end)
    }

    /** The client of [session] is gone, and everything it had or was to get. */
    private fun end(session: Session) {
        synchronized(session) {
            session.ended = true
            session.waiting.clear()
        }
        sessions.remove(session.viewer, session)
        byId.values.forEach { entries -> entries.forEach { it.forget(session) } }
    }

    // Entity ids are per world from 26.2, so the id of a display may name any other entity in another world.
    private fun find(entityId: Int, session: Session): Entry? {
        val entries = byId[entityId]
        if (worldOf == null) return entries?.singleOrNull()
        val world = worldOf(session.viewer)
        if (world == null) end(session)
        return entries?.firstOrNull { it.world == world }
    }

    /**
     * Has [shown] brought to the text [asked], on the viewer's thread. Everything that waits for a viewer shares one
     * turn there: a placeholder that every scene shows changes hundreds of displays at once.
     */
    private fun ask(shown: Shown, asked: Asked) {
        val session = shown.session
        val turn = Any()
        synchronized(session) {
            if (session.ended) return
            if (asked.order >= (session.waiting[shown]?.order ?: 0)) session.waiting[shown] = asked
            if (session.turn != null) return
            session.turn = turn
        }
        try {
            onViewer(session.viewer, { end(session) }) { take(session, turn) }
        } catch (refused: Throwable) {
            // Nobody will take this turn: what waits stays, and goes with whatever is asked for next.
            session.give(turn)
            throw refused
        }
    }

    /** Works through what waits for [session]. What is asked for meanwhile, also by a packet being sent, joins the end. */
    private fun take(session: Session, turn: Any) {
        var failure: Exception? = null
        try {
            if (!session.has(turn)) return
            val world = worldOf?.invoke(session.viewer)
            while (true) {
                val (shown, asked) = session.next(turn) ?: break
                try {
                    serve(shown, asked, world)
                } catch (thrown: Exception) {
                    // Thrown once the others were served, who get no other turn for what they wait for.
                    if (failure == null) failure = thrown
                }
            }
        } finally {
            session.give(turn)
        }
        failure?.let { throw it }
    }

    /** Renders [shown] unless [asked] has its new text, and sends it to its viewer, who is in the world [now]. */
    private fun serve(shown: Shown, asked: Asked, now: UUID?) {
        val entry = shown.entry
        if (!entry.has(shown)) return
        // Changing worlds clears a client's entities without a destroy packet; what it has under this id there is not the display.
        if (worldOf != null && now != entry.world) return entry.forget(shown.session)
        if (asked.text == null && shown.text != null) return
        val order = if (asked.text == null) renders.incrementAndGet() else asked.order
        if (order < shown.order) return
        val text = asked.text ?: try {
            entry.render(shown.session.viewer)
        } catch (failure: Exception) {
            // The shared text stays until the next packet of the display asks again.
            return failed(failure)
        }
        if (!entry.has(shown)) return
        shown.order = order
        // The same text again is sent only when it did not get through before.
        if (shown.text == text && !shown.unsent) return
        val rides = shown.asker === Thread.currentThread()
        shown.text = text
        shown.unsent = !rides
        if (rides) return
        // Silently: this module's own guard would only write the same text again.
        val values = EntityValues.of { set(EntityField.TEXT, text) }
        val sent = packets.send(shown.session.viewer, EntityMetadata(entry.entityId, values), silently = true)
        if (sent is SculkResult.Success) shown.unsent = false
    }

    /** A text whose render began as number [order]; without [text], the first render, which begins in the viewer's turn. */
    private class Asked(val text: Component?, val order: Long)

    /**
     * One client of [viewer], from its first display until they leave. Its lock guards what is in here and who is
     * added to it, and is never held while a text renders or a packet is sent.
     */
    private class Session(val viewer: UUID) {
        var ended = false

        /** The newest text asked for per display. */
        val waiting = LinkedHashMap<Shown, Asked>()

        /** The one turn asked of the viewer's thread, from then until it has served everything that waits. */
        var turn: Any? = null

        @Synchronized
        fun has(turn: Any): Boolean = this.turn === turn

        @Synchronized
        fun next(turn: Any): Pair<Shown, Asked>? {
            val first = waiting.entries.firstOrNull()
            if (first == null) give(turn)
            return first?.toPair()?.also { waiting.remove(it.first) }
        }

        @Synchronized
        fun give(turn: Any) {
            if (this.turn === turn) this.turn = null
        }
    }

    /** What the client of [session] has of the entity of [entry]: null text until it rendered, and the shared text shows. */
    private class Shown(val entry: Entry, val session: Session) {
        @Volatile var text: Component? = null

        // The number of [text], and whether it still has to reach the client in a packet of its own; only the session's
        // turn uses them.
        var order = 0L
        var unsent = false

        // The thread inside textFor while it asks for a render: a render run inline there rides on that packet.
        @Volatile var asker: Thread? = null
    }

    private inner class Entry(val world: UUID, val entityId: Int, val render: (UUID) -> Component) : RenderedText {
        // A viewer is here exactly while their client has the entity.
        private val shown = ConcurrentHashMap<UUID, Shown>()

        @Volatile private var closed = false

        // A view, not a copy: a scene asks for it on every placeholder change, for every text it has.
        override val viewers: Set<UUID> = Collections.unmodifiableSet(shown.keys)

        /** The text for [session], or null while it renders on the viewer's thread; a placeholder may block or touch the world. */
        fun textFor(session: Session): Component? {
            // Under the lock, so nothing is added to a session that has ended and was cleared.
            val mine = synchronized(session) { if (session.ended) null else pair(session) } ?: return null
            mine.text?.let { return it }
            mine.asker = Thread.currentThread()
            try {
                ask(mine, Asked(null, 0))
            } catch (failure: Exception) {
                // Not for the guard to fail over: it would be detached for everyone after a few of these.
                failed(failure)
            } finally {
                mine.asker = null
            }
            // A guard called on the viewer's own thread, as ProtocolLib may on Paper, renders at once: this packet carries it.
            return mine.text
        }

        private fun pair(session: Session): Shown? = shown.compute(session.viewer) { _, had ->
            if (closed) null else had?.takeIf { it.session === session } ?: Shown(this, session)
        }

        /** Whether [its] is still what its client has: it may have lost the display, and got it anew since. */
        fun has(its: Shown): Boolean = !closed && shown[its.session.viewer] === its

        fun forget(viewer: UUID) {
            shown.remove(viewer)
        }

        fun forget(session: Session) {
            shown.computeIfPresent(session.viewer) { _, had -> had.takeIf { it.session !== session } }
        }

        override fun send(viewer: UUID, text: Component) {
            shown[viewer]?.let { ask(it, Asked(text, renders.incrementAndGet())) }
        }

        override fun redraw(viewer: UUID, render: () -> Component) {
            val its = shown[viewer] ?: return
            val order = renders.incrementAndGet()
            ask(its, Asked(render(), order))
        }

        override fun close() {
            if (closed) return
            closed = true
            shown.clear()
            byId.computeIfPresent(entityId) { _, entries -> entries.apply { remove(this@Entry) }.ifEmpty { null } }
        }
    }
}
