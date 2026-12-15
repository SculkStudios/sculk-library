package studio.sculk.npc

import net.kyori.adventure.key.Key
import org.bukkit.Material
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.getOrThrow
import studio.sculk.npc.testing.FakeNpcActions
import kotlin.time.Duration.Companion.seconds

class NpcActionsTest {
    private val ferry = npcActions {
        requireItem(Material.GOLD_NUGGET, amount = 3, take = true, otherwise = "<danger>The ferry costs 3 gold.")
        message("<primary>All aboard, <player>!")
        sound(Key.key("entity.boat.paddle_water"))
        delay(2.seconds)
        command("/warp island")
        console("give {player} bread 1")
    }

    @Test
    fun `steps run in order and a delay holds the rest until it passes`() {
        val fake = FakeNpcActions(items = mapOf(Material.GOLD_NUGGET to 5))
        fake.click(ferry)
        assertEquals(listOf("message <primary>All aboard, <player>!", "sound minecraft:entity.boat.paddle_water"), fake.transcript)
        fake.tick(39)
        assertEquals(2, fake.transcript.size)
        fake.tick()
        assertEquals(listOf("command warp island", "console give Steve bread 1"), fake.transcript.drop(2))
        assertEquals(mapOf(Material.GOLD_NUGGET to 2), fake.items)
    }

    @Test
    fun `a requirement the player does not meet stops the run before anything happens`() {
        val fake = FakeNpcActions(items = mapOf(Material.GOLD_NUGGET to 2))
        fake.click(ferry)
        fake.tick(100)
        assertEquals(1, fake.transcript.size)
        assertTrue(fake.transcript.single().startsWith("refused RequireItem"))
        assertEquals(mapOf(Material.GOLD_NUGGET to 2), fake.items)
    }

    @Test
    fun `a click while the player's run is waiting is ignored, so items are spent once`() {
        val fake = FakeNpcActions(items = mapOf(Material.GOLD_NUGGET to 6))
        repeat(5) { fake.click(ferry) }
        assertEquals(mapOf(Material.GOLD_NUGGET to 3), fake.items)
        fake.tick(40)
        fake.click(ferry)
        assertEquals(emptyMap<Material, Int>(), fake.items)
    }

    @Test
    fun `a name that could smuggle arguments into a command is never substituted`() {
        assertEquals("give Steve bread", NpcActions.command("give {player} bread", "Steve"))
        assertEquals(null, NpcActions.command("give {player} bread", "@a op"))
        assertEquals("spawn", NpcActions.command("spawn", "@a op"))
        val fake = FakeNpcActions(name = "@a")
        fake.click(npcActions { console("op {player}") })
        assertTrue(fake.transcript.single().startsWith("refused ConsoleCommand"))
    }

    @Test
    fun `steps parse from configuration lines`() {
        val parsed = NpcActions.parse(
            isItem = { true },
            lines =
            listOf(
                "permission: vip.ferry | <danger>VIPs only",
                "item: gold_nugget 3 take | <danger>Three gold, please",
                "message: <primary>Hello <player>",
                "sound: minecraft:entity.villager.yes 0.5 1.2",
                "delay: 2s",
                "delay: 10t",
                "command: /spawn",
                "console: say {player} sailed",
                "transfer: play.example.net:25566",
            ),
        ).getOrThrow()
        assertEquals(
            listOf(
                NpcStep.RequirePermission("vip.ferry", "<danger>VIPs only"),
                NpcStep.RequireItem(Material.GOLD_NUGGET, 3, true, "<danger>Three gold, please"),
                NpcStep.Message("<primary>Hello <player>"),
                NpcStep.PlaySound(Key.key("entity.villager.yes"), 0.5f, 1.2f),
                NpcStep.Delay(40),
                NpcStep.Delay(10),
                NpcStep.PlayerCommand("spawn"),
                NpcStep.ConsoleCommand("say {player} sailed"),
                NpcStep.Transfer("play.example.net", 25566),
            ),
            parsed.steps,
        )
    }

    @Test
    fun `a line that is not a step names itself`() {
        val lines = listOf(
            "teleport: 0 0 0",
            "delay: forever",
            "item: unobtanium",
            "transfer: host",
            "sound: Not A Key",
            "message:",
            "permission: rank.one rank.two",
            "permission: | Missing",
        )
        for (bad in lines) {
            val failure = NpcActions.parse(isItem = { true }, lines = listOf("message: hi", bad)) as SculkFailure.InvalidInput
            assertEquals("NPC action 2", failure.location, bad)
        }
    }
}
