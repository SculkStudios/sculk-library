package studio.sculk.game.paper

import org.bukkit.GameMode
import org.bukkit.Location
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PlayerSnapshotTest {
    private fun PlayerState.counters() = listOf(foodLevel, level, totalExperience, fireTicks, remainingAir)

    private val maxHealth: (org.bukkit.entity.Player) -> Double = { 20.0 }

    private fun PlayerState.alter() {
        gameMode = GameMode.ADVENTURE
        health = 3.0
        foodLevel = 4
        saturation = 0f
        exhaustion = 2f
        level = 30
        exp = 0.5f
        totalExperience = 1395
        allowFlight = true
        flying = true
        fireTicks = 80
        fallDistance = 12f
        remainingAir = 10
        location = Location(null, 500.0, 80.0, 500.0)
    }

    @Test
    fun `restoring puts back every saved part as it was when captured`() {
        val state = PlayerState().apply {
            gameMode = GameMode.SURVIVAL
            health = 17.5
            foodLevel = 18
            saturation = 2.5f
            exhaustion = 1f
            level = 7
            exp = 0.25f
            totalExperience = 120
            fireTicks = 0
            fallDistance = 0f
            remainingAir = 300
        }
        val snapshot = PlayerSnapshot.capture(state.player)
        state.alter()

        snapshot.restore(state.player, maxHealth)

        assertEquals(GameMode.SURVIVAL, state.gameMode)
        assertEquals(17.5, state.health)
        assertEquals(listOf(18, 7, 120, 0, 300), state.counters())
        assertEquals(listOf(2.5f, 1f, 0.25f, 0f), listOf(state.saturation, state.exhaustion, state.exp, state.fallDistance))
        assertFalse(state.allowFlight)
        assertFalse(state.flying)
        assertEquals(1, state.effectsCleared)
    }

    @Test
    fun `the location comes back last, by teleport, and only when asked for`() {
        val state = PlayerState()
        val snapshot = PlayerSnapshot.capture(state.player)
        val where = state.location
        state.alter()

        snapshot.restore(state.player, maxHealth, withLocation = false)
        assertTrue(state.teleports.isEmpty())

        snapshot.restore(state.player, maxHealth)
        assertEquals(listOf(where), state.teleports)
        assertEquals(where, snapshot.savedLocation)
    }

    @Test
    fun `a snapshot restores only the parts it saved`() {
        val state = PlayerState().apply { health = 12.0 }
        val snapshot = PlayerSnapshot.capture(state.player, setOf(PlayerPart.HEALTH))
        state.alter()

        snapshot.restore(state.player, maxHealth)

        assertEquals(12.0, state.health)
        assertEquals(GameMode.ADVENTURE, state.gameMode)
        assertEquals(30, state.level)
        assertTrue(state.teleports.isEmpty())
        assertNull(snapshot.savedLocation)
        assertEquals(0, state.effectsCleared)
    }

    @Test
    fun `restored health never exceeds the player's maximum health now`() {
        val state = PlayerState().apply { health = 40.0 }
        val snapshot = PlayerSnapshot.capture(state.player, setOf(PlayerPart.HEALTH))

        snapshot.restore(state.player, maxHealth = { 20.0 })

        assertEquals(20.0, state.health)
    }

    @Test
    fun `a player who may not fly is never left flying`() {
        val state = PlayerState().apply {
            allowFlight = false
            flying = false
        }
        val snapshot = PlayerSnapshot.capture(state.player, setOf(PlayerPart.FLIGHT))
        state.allowFlight = true
        state.flying = true

        snapshot.restore(state.player, maxHealth)

        assertFalse(state.allowFlight)
        assertFalse(state.flying)
    }

    @Test
    fun `resetting gives a clean start and leaves location and game mode to the game`() {
        val state = PlayerState().apply { alter() }
        val where = state.location

        PlayerSnapshot.reset(state.player, PlayerPart.ALL, maxHealth)

        assertEquals(20.0, state.health)
        assertEquals(listOf(20, 0, 0, 0, PlayerState.MAX_AIR), state.counters())
        assertFalse(state.flying)
        assertFalse(state.allowFlight)
        assertEquals(1, state.effectsCleared)
        assertEquals(GameMode.ADVENTURE, state.gameMode)
        assertEquals(where, state.location)
        assertTrue(state.teleports.isEmpty())
    }

    @Test
    fun `resetting only some parts leaves the rest alone`() {
        val state = PlayerState().apply { alter() }

        PlayerSnapshot.reset(state.player, setOf(PlayerPart.FOOD), maxHealth)

        assertEquals(20, state.foodLevel)
        assertEquals(3.0, state.health)
        assertEquals(30, state.level)
    }

    @Test
    fun `an inventory restore replaces the whole inventory with the saved one`() {
        val state = PlayerState()
        val snapshot = PlayerSnapshot.capture(state.player, setOf(PlayerPart.INVENTORY))
        state.contents = arrayOfNulls(state.contents.size)

        snapshot.restore(state.player, maxHealth)

        assertEquals(41, state.contents.size)
        assertTrue(state.contents.all { it == null })
    }
}
