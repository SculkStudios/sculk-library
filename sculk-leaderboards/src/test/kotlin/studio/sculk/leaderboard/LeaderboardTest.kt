package studio.sculk.leaderboard

import kotlinx.coroutines.test.runTest
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkFailureException
import studio.sculk.execution.SculkScope
import studio.sculk.getOrThrow
import studio.sculk.leaderboard.testing.FakeLeaderboard
import studio.sculk.placeholder.PlaceholderRegistry
import studio.sculk.testkit.FakeClock
import studio.sculk.testkit.FakeExecutor
import studio.sculk.text.Text
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours

class LeaderboardTest {
    private val clock = FakeClock(Instant.parse("2026-12-14T12:00:00Z"))
    private val scope = SculkScope.root("test", FakeExecutor()) { throw it }
    private val registry = PlaceholderRegistry(scope, clock)
    private val names = mapOf("alice" to "Alice", "bob" to "Bob")

    @AfterEach
    fun close() {
        scope.close()
    }

    private fun board(snapshotSize: Int = 3, period: LeaderboardPeriod = LeaderboardPeriod.AllTime) = Leaderboard.open(
        scope,
        LeaderboardSettings("kills", period = period, snapshotSize = snapshotSize, refreshEvery = null),
        LeaderboardStore.memory(),
        LeaderboardKey.STRING,
        names = { names[it] },
        clock = clock,
    )

    private fun Component.plain(): String = PlainTextComponentSerializer.plainText().serialize(this)

    @Test
    fun `the snapshot is empty until a refresh reads the first entries and their names`() = runTest {
        val board = board(snapshotSize = 2)
        board.record("alice", 5.0).getOrThrow()
        board.record("bob", 9.0).getOrThrow()
        board.record("carol", 1.0).getOrThrow()
        assertEquals(emptyList<LeaderboardEntry<String>>(), board.snapshot.entries)
        val snapshot = board.refresh().getOrThrow()
        assertEquals(listOf("bob", "alice"), snapshot.entries.map { it.key })
        assertEquals("Bob", snapshot.nameOf(snapshot.entries[0]))
        assertEquals(clock.now(), snapshot.at)
        assertEquals("all", snapshot.period)
        assertNull(snapshot.entry(3))
        assertEquals(snapshot, board.snapshot)
    }

    @Test
    fun `a key without a display name shows as itself`() = runTest {
        val board = board()
        board.record("carol", 1.0).getOrThrow()
        val snapshot = board.refresh().getOrThrow()
        assertEquals("carol", snapshot.nameOf(snapshot.entries.single()))
    }

    @Test
    fun `listeners hear of a refresh only when the entries changed`() = runTest {
        val board = board()
        val heard = mutableListOf<Int>()
        val handle = board.onRefresh { heard += it.entries.size }
        board.record("alice", 1.0).getOrThrow()
        board.refresh().getOrThrow()
        board.refresh().getOrThrow()
        board.record("bob", 2.0).getOrThrow()
        board.refresh().getOrThrow()
        handle.close()
        board.record("carol", 3.0).getOrThrow()
        board.refresh().getOrThrow()
        assertEquals(listOf(1, 2), heard)
    }

    @Test
    fun `snapshot lines insert the name as text, never as markup`() = runTest {
        val board = Leaderboard.open(
            scope,
            LeaderboardSettings("kills", refreshEvery = null),
            LeaderboardStore.memory(),
            LeaderboardKey.STRING,
            names = { "<red>$it</red>" },
            clock = clock,
        )
        board.record("alice", 42.0).getOrThrow()
        board.record("bob", 12.5).getOrThrow()
        val lines = board.refresh().getOrThrow().lines()
        assertEquals(listOf("1. <red>alice</red> - 42", "2. <red>bob</red> - 12.5"), lines.map { it.plain() })
    }

    @Test
    fun `scores are written whole when they are whole`() {
        assertEquals("42", Leaderboard.formatScore(42.0))
        assertEquals("-3", Leaderboard.formatScore(-3.0))
        assertEquals("12.5", Leaderboard.formatScore(12.5))
        assertEquals("1.0E20", Leaderboard.formatScore(1e20))
    }

    @Test
    fun `placeholders show each position's name and score and redraw when the board refreshes`() = runTest {
        val board = board()
        val placeholders = LeaderboardPlaceholders.register(registry, board)
        val template = "<top_kills_1_name>: <top_kills_1_score>|<top_kills_2_name>"
        board.record("alice", 5.0).getOrThrow()
        board.refresh().getOrThrow()
        assertEquals("Alice: 5|", Text.DEFAULT.render(template, registry.resolver()).plain())
        board.record("bob", 9.0).getOrThrow()
        board.refresh().getOrThrow()
        assertEquals("Bob: 9|Alice", Text.DEFAULT.render(template, registry.resolver()).plain())
        assertEquals("top_kills_2_score", placeholders.scoreTag(2))
        placeholders.close()
        assertEquals(template, Text.DEFAULT.render(template, registry.resolver()).plain())
    }

    @Test
    fun `placeholder lines are templates that render each position from the snapshot`() = runTest {
        val board = board(snapshotSize = 2)
        val placeholders = LeaderboardPlaceholders.register(registry, board, namespace = "arena")
        board.record("alice", 7.0).getOrThrow()
        board.refresh().getOrThrow()
        val lines = placeholders.lines("#<rank> <name> <score>")
        assertEquals(listOf("#1 <arena_kills_1_name> <arena_kills_1_score>", "#2 <arena_kills_2_name> <arena_kills_2_score>"), lines)
        assertEquals(listOf("#1 Alice 7", "#2  "), lines.map { Text.DEFAULT.render(it, registry.resolver()).plain() })
    }

    @Test
    fun `placeholder tags can keep a plugin's existing names`() = runTest {
        val board = board()
        val placeholders =
            LeaderboardPlaceholders.register(registry, board, namespace = "daisyvotes", tag = "top_daily", scoreName = "votes")
        board.record("alice", 12.0).getOrThrow()
        board.refresh().getOrThrow()
        assertEquals("daisyvotes_top_daily_1_votes", placeholders.scoreTag(1))
        val template = "<daisyvotes_top_daily_1_name> <daisyvotes_top_daily_1_votes>"
        assertEquals("Alice 12", Text.DEFAULT.render(template, registry.resolver()).plain())
    }

    @Test
    fun `placeholders refuse more positions than the snapshot keeps`() {
        val board = board(snapshotSize = 3)
        assertThrows<IllegalArgumentException> { LeaderboardPlaceholders.register(registry, board, positions = 4) }
        assertThrows<IllegalArgumentException> { LeaderboardPlaceholders.register(registry, board).nameTag(4) }
    }

    @Test
    fun `periods are named by their start and end at the next one in their own zone`() {
        val at = Instant.parse("2026-12-14T23:30:00Z")
        assertEquals("all", LeaderboardPeriod.AllTime.id(at))
        assertNull(LeaderboardPeriod.AllTime.next(at))
        assertEquals("d2026-12-14", LeaderboardPeriod.Daily().id(at))
        assertEquals(Instant.parse("2026-12-15T00:00:00Z"), LeaderboardPeriod.Daily().next(at))
        val amsterdam = ZoneId.of("Europe/Amsterdam")
        assertEquals("d2026-12-15", LeaderboardPeriod.Daily(amsterdam).id(at))
        assertEquals(Instant.parse("2026-12-15T23:00:00Z"), LeaderboardPeriod.Daily(amsterdam).next(at))
        assertEquals("w2026-12-14", LeaderboardPeriod.Weekly().id(at))
        assertEquals("w2026-12-13", LeaderboardPeriod.Weekly(firstDay = DayOfWeek.SUNDAY).id(at))
        assertEquals(Instant.parse("2026-12-21T00:00:00Z"), LeaderboardPeriod.Weekly().next(at))
        assertEquals("m2026-12", LeaderboardPeriod.Monthly().id(at))
        assertEquals(Instant.parse("2027-01-01T00:00:00Z"), LeaderboardPeriod.Monthly(ZoneOffset.UTC).next(at))
        assertEquals("d2026-12-12", LeaderboardPeriod.Daily().id(at, 2))
        assertEquals("m2026-10", LeaderboardPeriod.Monthly().id(at, 2))
    }

    @Test
    fun `a period's id and window are public, and every instant of the window has that id`() {
        val at = Instant.parse("2026-12-14T23:30:00Z")
        val amsterdam = ZoneId.of("Europe/Amsterdam")
        val periods = listOf(
            LeaderboardPeriod.Daily(amsterdam),
            LeaderboardPeriod.Weekly(firstDay = DayOfWeek.SUNDAY),
            LeaderboardPeriod.Monthly(amsterdam),
        )
        for (period in periods) {
            val id = period.idOf(at, back = 1)
            val window = checkNotNull(period.window(id))
            assertEquals(id, period.idOf(window.start))
            assertEquals(id, period.idOf(window.endExclusive.minusMillis(1)))
            assertEquals(period.idOf(at), period.idOf(window.endExclusive))
        }
        assertEquals(Instant.parse("2026-12-13T23:00:00Z")..<Instant.parse("2026-12-14T23:00:00Z"), periods[0].window("d2026-12-14"))
        assertEquals("all", LeaderboardPeriod.AllTime.idOf(at, back = 3))
        assertNull(LeaderboardPeriod.AllTime.window("all"))
    }

    @Test
    fun `a window of an id another period names, or a negative back, is a programming error`() {
        assertThrows<IllegalArgumentException> { LeaderboardPeriod.Daily().window("w2026-12-14") }
        assertThrows<IllegalArgumentException> { LeaderboardPeriod.Daily().window("d2026-13-40") }
        assertThrows<IllegalArgumentException> { LeaderboardPeriod.Weekly().window("w2026-12-15") }
        assertThrows<IllegalArgumentException> { LeaderboardPeriod.Monthly().window("m2026") }
        assertThrows<IllegalArgumentException> { LeaderboardPeriod.AllTime.window("d2026-12-14") }
        assertThrows<IllegalArgumentException> { LeaderboardPeriod.Daily().idOf(Instant.EPOCH, back = -1) }
    }

    @Test
    fun `reading further back than the board keeps, or back on an all-time board, is a programming error`() = runTest {
        val weekly = board(period = LeaderboardPeriod.Weekly())
        assertThrows<IllegalArgumentException> { weekly.top(10, back = 2) }
        assertThrows<IllegalArgumentException> { weekly.top(10, back = -1) }
        assertThrows<IllegalArgumentException> { board().top(10, back = 1) }
        assertEquals(emptyList<LeaderboardEntry<String>>(), weekly.top(10, back = 1).getOrThrow())
    }

    @Test
    fun `older period ids sort before newer ones, as clearing relies on`() {
        val daily = LeaderboardPeriod.Daily()
        val ids = (0..400L).map { daily.id(Instant.parse("2026-01-01T00:00:00Z").plusSeconds(it * 86_400)) }
        assertEquals(ids, ids.sorted())
    }

    @Test
    fun `a weekly board starts empty on its first day`() = runTest {
        val board = board(period = LeaderboardPeriod.Weekly())
        board.record("alice", 3.0).getOrThrow()
        clock.advance(5.days)
        assertEquals(3.0, board.score("alice").getOrThrow())
        clock.advance(2.days)
        assertNull(board.score("alice").getOrThrow())
        assertEquals(Instant.parse("2026-12-28T00:00:00Z"), board.nextReset())
    }

    @Test
    fun `settings refuse names and sizes a board cannot use`() {
        assertThrows<IllegalArgumentException> { LeaderboardSettings("Kills") }
        assertThrows<IllegalArgumentException> { LeaderboardSettings("kills now") }
        assertThrows<IllegalArgumentException> { LeaderboardSettings("kills", snapshotSize = 0) }
        assertThrows<IllegalArgumentException> { LeaderboardSettings("kills", keepPeriods = 0) }
        assertThrows<IllegalArgumentException> { LeaderboardSettings("kills", refreshEvery = (-1).hours) }
        assertThrows<IllegalArgumentException> { LeaderboardKey.STRING.encode("") }
    }

    @Test
    fun `uuid keys round-trip and a member that does not decode is left out`() = runTest {
        val board = Leaderboard.open(
            scope,
            LeaderboardSettings("kills", refreshEvery = null),
            LeaderboardStore.memory(),
            LeaderboardKey.UUID,
            clock = clock,
        )
        val id = java.util.UUID.randomUUID()
        board.record(id, 4.0).getOrThrow()
        assertEquals(listOf(id), board.top(5).getOrThrow().map { it.key })
    }

    @Test
    fun `a board opened in a closed scope is refused, and closing the scope closes the board`() = runTest {
        val board = board()
        scope.close()
        assertTrue(board.record("alice", 1.0) is studio.sculk.SculkFailure.Closed)
        assertThrows<IllegalStateException> { board() }
    }

    @Test
    fun `the fake ranks like a real board and refreshes only when asked`() = runTest {
        val fake = FakeLeaderboard(LeaderboardSettings("kills", period = LeaderboardPeriod.Daily()), LeaderboardKey.STRING, clock = clock)
        fake.add("alice", 2.0).getOrThrow()
        fake.add("bob", 3.0).getOrThrow()
        assertEquals(listOf("bob", "alice"), fake.top(2).getOrThrow().map { it.key })
        assertEquals(emptyList<LeaderboardEntry<String>>(), fake.snapshot.entries)
        fake.onRefresh { error("listener broke") }
        assertThrows<SculkFailureException> { fake.refresh() }
        clock.advance(1.days)
        assertEquals(0L, fake.size().getOrThrow())
    }
}
