package studio.sculk.presentation.packets

import net.kyori.adventure.text.Component
import studio.sculk.annotation.SculkExperimental
import studio.sculk.packet.ClientboundPacket
import studio.sculk.packet.Packets
import studio.sculk.packet.PlayerInfoAdd
import studio.sculk.packet.PlayerInfoRemove
import studio.sculk.packet.ProfileTextures
import java.util.UUID
import java.util.concurrent.ThreadLocalRandom

/** One slot of a [PacketTabLayout]: [text], the head of [skin] (the default skin when null) and [latency] in milliseconds as signal bars. */
@SculkExperimental
public data class TabSlot(public val text: Component, public val skin: ProfileTextures? = null, public val latency: Int = 0) {
    init {
        require(latency >= 0) { "a latency is never negative, but was $latency" }
    }
}

/**
 * A tab list of fixed slots, [COLUMNS] columns of [ROWS], drawn with fake entries sent as packets to each viewer
 * on its own: every viewer may see their own slots, and the server's player list is never touched. The client
 * fills the tab list column by column and shows [SLOTS] entries at most, so the slots take the whole list and
 * real players drop out of view while it shows; they come back when it hides.
 *
 * Entries sort first by list order on 1.21.2 and later clients, and by profile name on older ones, which see the
 * same layout as long as no real player is in a scoreboard team the client sorts ahead. Each change sends only the
 * slots that changed; a new skin replaces its entry. Thread-safe; from any thread.
 */
@SculkExperimental
public class PacketTabLayout(private val packets: Packets) {
    private val lock = Any()
    private val id = "%06x".format(ThreadLocalRandom.current().nextInt(1 shl 24))
    private val base = ThreadLocalRandom.current().nextLong()
    private val shown = HashMap<UUID, List<TabSlot>>()
    private var closed = false

    /**
     * Shows [slots] to [viewer], by slot number from 0 at the top of the first column (see [slot]); a slot left
     * out is blank. Throws [IllegalArgumentException] for a slot outside 0 until [SLOTS].
     */
    public fun show(viewer: UUID, slots: Map<Int, TabSlot>) {
        slots.keys.forEach { require(it in 0 until SLOTS) { "a tab slot is from 0 to ${SLOTS - 1}, not $it" } }
        synchronized(lock) {
            if (closed) return
            val before = shown[viewer]
            val now = List(SLOTS) { slots[it] ?: BLANK }
            for (index in 0 until SLOTS) {
                val old = before?.get(index)
                val new = now[index]
                if (old == new) continue
                // The client keeps an entry's profile, and with it the skin, until the entry is removed.
                if (old != null && old.skin != new.skin) send(viewer, PlayerInfoRemove(listOf(uuid(index))))
                send(viewer, entry(index, new))
            }
            shown[viewer] = now
        }
    }

    /** Removes the layout from [viewer]'s tab list, which shows the real players again. */
    public fun hide(viewer: UUID) {
        synchronized(lock) {
            if (shown.remove(viewer) != null) send(viewer, PlayerInfoRemove(List(SLOTS, ::uuid)))
        }
    }

    /** Forgets [viewer], who disconnected; their client dropped every entry with them. */
    public fun left(viewer: UUID) {
        synchronized(lock) { shown.remove(viewer) }
    }

    /** Hides the layout from every viewer; nothing shows afterwards. */
    public fun close() {
        synchronized(lock) {
            shown.keys.toList().forEach(::hide)
            closed = true
        }
    }

    private fun entry(index: Int, slot: TabSlot) = PlayerInfoAdd(
        uuid(index),
        "!$id${"%02d".format(index)}",
        slot.skin,
        listed = true,
        displayName = slot.text,
        latency = slot.latency,
        // Above every real player, whose order is 0, and slot 0 first.
        listOrder = FIRST_ORDER - index,
    )

    private fun uuid(index: Int): UUID = UUID(base, index.toLong())

    private fun send(viewer: UUID, packet: ClientboundPacket) {
        // A viewer who has just left fails here; their client is gone with every entry.
        packets.send(viewer, packet)
    }

    @SculkExperimental
    public companion object {
        public const val COLUMNS: Int = 4
        public const val ROWS: Int = 20
        public const val SLOTS: Int = COLUMNS * ROWS

        private const val FIRST_ORDER = 10_000
        private val BLANK = TabSlot(Component.empty())

        /** The slot number of [row] in [column], both from 0 at the top left. */
        public fun slot(column: Int, row: Int): Int {
            require(column in 0 until COLUMNS && row in 0 until ROWS) { "a tab slot is in columns 0 to 3 and rows 0 to 19" }
            return column * ROWS + row
        }
    }
}
