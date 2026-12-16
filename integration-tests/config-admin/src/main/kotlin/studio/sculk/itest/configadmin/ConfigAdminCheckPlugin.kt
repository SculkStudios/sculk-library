package studio.sculk.itest.configadmin

import kotlinx.serialization.Serializable
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.plugin.java.JavaPlugin
import studio.sculk.ResourceScope
import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import studio.sculk.config.ConfigFile
import studio.sculk.config.NotBlank
import studio.sculk.config.Range
import studio.sculk.config.SculkConfig
import studio.sculk.config.admin.ConfigAdmin
import studio.sculk.config.admin.ConfigAdminMenuConfig
import studio.sculk.config.admin.ConfigAdminSurface
import studio.sculk.dialog.Dialogs
import studio.sculk.getOrThrow
import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.Sculk
import studio.sculk.inventory.MenuItemConfig
import studio.sculk.inventory.Menus
import studio.sculk.itest.bot.BotDriver
import studio.sculk.itest.bot.slots
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import studio.sculk.itest.harness.Scenarios

enum class Mode { SURVIVAL, HARD_CORE }

@Serializable
data class Prize(val name: String = "prize", @Range(min = 1, max = 100) val weight: Int = 1)

@Serializable
data class RewardSettings(val prizes: List<Prize> = listOf(Prize("diamonds", 10), Prize("emeralds", 5)))

@Serializable
data class ShopSettings(
    @NotBlank val title: String = "Shop",
    @Range(min = 1, max = 54) val slots: Int = 27,
    val open: Boolean = true,
    val mode: Mode = Mode.SURVIVAL,
)

@Serializable
data class EmptySettings(val lines: List<String> = emptyList(), val names: Map<String, String> = emptyMap())

/**
 * Opens the configuration editor for the test client and has it change and break settings, through
 * the dialog where the server has one and the menu where it does not. Writes `results.properties`
 * and stops the server.
 */
class ConfigAdminCheckPlugin : JavaPlugin(), Listener {
    private val results = Scenarios()
    private val joined = CompletableFuture<Player>()
    private lateinit var owner: PaperRuntime
    private lateinit var settings: ConfigFile<ShopSettings>
    private lateinit var rewards: ConfigFile<RewardSettings>
    private lateinit var empty: ConfigFile<EmptySettings>
    private lateinit var dialogs: Dialogs
    private lateinit var admin: ConfigAdmin
    private lateinit var menus: Menus
    private lateinit var sculk: PaperRuntime

    override fun onEnable() {
        sculk = Sculk.attach(this)
        // Each run edits the file, so it starts from the defaults or a rerun would see the last run's values.
        val file = dataFolder.toPath().resolve("shop.yml")
        Files.deleteIfExists(file)
        settings = SculkConfig.load<ShopSettings>(file).getOrThrow()
        val rewardsFile = dataFolder.toPath().resolve("rewards.yml")
        Files.deleteIfExists(rewardsFile)
        rewards = SculkConfig.load<RewardSettings>(rewardsFile).getOrThrow()
        val emptyFile = dataFolder.toPath().resolve("empty.yml")
        Files.deleteIfExists(emptyFile)
        empty = SculkConfig.load<EmptySettings>(emptyFile).getOrThrow()
        dialogs = Dialogs(sculk)
        owner = Sculk.attach(this)
        menus = Menus(owner)
        admin = ConfigAdmin(sculk, dialogs, menus)
        server.pluginManager.registerEvents(this, this)
        server.globalRegionScheduler.runDelayed(this, { thread(name = "config-admin-check") { check() } }, 20)
    }

    override fun onDisable() {
        owner.close()
        sculk.close()
    }

    @EventHandler
    fun onJoin(event: PlayerJoinEvent) {
        joined.complete(event.player)
    }

    private fun check() {
        try {
            BotDriver("SculkBot", server.port).use { bot ->
                bot.await("JOINED", 60)
                val player = joined.get(30, TimeUnit.SECONDS)
                if (dialogs.isAvailable) dialogPath(bot, player) else menuPath(bot, player)
                listPath(bot, player)
                surfacePath(bot, player)
            }
        } catch (failure: Throwable) {
            results.putIfAbsent("editor-saves-changes", "FAIL: ${failure::class.simpleName}: ${failure.message}")
        }
        owner.close()
        dataFolder.mkdirs()
        results.write(File(dataFolder, "results.properties"))
        server.globalRegionScheduler.run(this) { server.shutdown() }
    }

    private fun dialogPath(bot: BotDriver, player: Player) {
        results.verdict("editor-saves-changes") {
            admin.open(player, settings).getOrThrow()
            val form = bot.await("DIALOG")
            check(form.fields[2] == "f0:text|f1:number_range|f2:boolean|f3:single_option") { "inputs ${form.fields[2]}" }
            bot.answerDialog("Save", "f0" to "Shop", "f1" to 45, "f2" to false, "f3" to "hard-core")
            val said = bot.await("CHAT") { it.fields[0].startsWith("Saved") || it.fields[0].startsWith("Not saved") }
            val value = settings.value
            (said.fields[0] == "Saved 3 change(s)." && value == ShopSettings("Shop", 45, false, Mode.HARD_CORE)) to "said '${said.fields[0]}', value $value"
        }
        results.verdict("invalid-changes-are-refused") {
            admin.open(player, settings).getOrThrow()
            bot.await("DIALOG")
            bot.answerDialog("Save", "f0" to "", "f1" to 45, "f2" to false, "f3" to "hard-core")
            val said = bot.await("CHAT") { it.fields[0].startsWith("Saved") || it.fields[0].startsWith("Not saved") }
            (said.fields[0].startsWith("Not saved: shop.yml: title") && settings.value.title == "Shop") to "said '${said.fields[0]}'"
        }
    }

    private fun menuPath(bot: BotDriver, player: Player) {
        results.verdict("editor-saves-changes") {
            admin.open(player, settings).getOrThrow()
            bot.await("WINDOW")
            val slots = bot.await("CONTENT").slots()
            check(slots[2] == "open") { "the menu shows $slots" }
            bot.click(2) // stages the switch; nothing is written until Save
            bot.awaitSlot(DISCARD, "Discard")
            check(settings.value.open) { "a click saved before Save" }
            bot.click(SAVE)
            val said = bot.await("CHAT") { it.fields[0].startsWith("Saved") || it.fields[0].startsWith("Not saved") }
            (said.fields[0] == "Saved 1 change(s)." && !settings.value.open) to "said '${said.fields[0]}', value ${settings.value}"
        }
        results.verdict("invalid-changes-are-refused") {
            bot.click(1, "DROP") // Q on a number asks for a value in an anvil
            bot.await("WINDOW") { it.fields[1] == "ANVIL" }
            bot.rename("99")
            bot.awaitSlot(2, "99")
            bot.click(2)
            val said = bot.await("CHAT") { it.fields[0].startsWith("Not changed") || it.fields[0].startsWith("Saved") }
            bot.closeWindow()
            (said.fields[0].startsWith("Not changed: shop.yml: slots") && settings.value.slots == 27) to "said '${said.fields[0]}'"
        }
    }

    // The chest menu on every version: a list opens to its entries, which are copied, deleted and saved as one draft.
    @OptIn(SculkExperimental::class)
    private fun listPath(bot: BotDriver, player: Player) {
        results.verdict("list-entries-are-edited") {
            val menu = ConfigAdmin(sculk, dialogs, menus, surfaces = listOf(ConfigAdminSurface.MENU))
            menu.open(player, rewards).getOrThrow()
            val file = bot.await("WINDOW") { it.fields[2] == "rewards.yml" }.fields[0]
            bot.awaitView(file) { it[0] == "prizes" }
            // The list draws its entries, then reopens under its breadcrumb title; a click before that lands on the old window.
            bot.click(0)
            val list = bot.await("WINDOW") { it.fields[2] == "rewards.yml › prizes" }.fields[0]
            bot.awaitView(list) { it[1] == "#2" }
            bot.click(0, "SHIFT") // copies diamonds below itself
            bot.awaitView(list) { it[2] == "#3" }
            bot.click(2, "DROP") // the first Q only asks for a second
            bot.click(2, "DROP") // deletes emeralds
            bot.click(SAVE)
            val said = bot.await("CHAT") { it.fields[0].startsWith("Saved") || it.fields[0].startsWith("Not saved") }
            bot.closeWindow()
            val names = rewards.value.prizes.map { it.name }
            (said.fields[0] == "Saved 2 change(s)." && names == listOf("diamonds", "diamonds")) to "said '${said.fields[0]}', prizes $names"
        }
    }

    // Which surface the public call opens for a section, and what it refuses before anything opens.
    @OptIn(SculkExperimental::class)
    private fun surfacePath(bot: BotDriver, player: Player) {
        val both = listOf(ConfigAdminSurface.DIALOG, ConfigAdminSurface.MENU)
        val dialogFirst = ConfigAdmin(sculk, dialogs, menus, surfaces = both)
        results.verdict("an-empty-list-or-map-opens-the-menu") {
            val opened = listOf("lines", "names").map { section ->
                dialogFirst.show(player, empty, section = section).getOrThrow()
                bot.await("WINDOW") { it.fields[2] == "empty.yml › $section" }.fields[1].also { bot.closeWindow() }
            }
            (opened.size == 2) to "opened $opened"
        }
        results.verdict("a-dialog-alone-refuses-an-empty-list") {
            val refused = ConfigAdmin(sculk, dialogs, menus, surfaces = listOf(ConfigAdminSurface.DIALOG)).show(player, empty, section = "lines")
            val expected = if (dialogs.isAvailable) SculkFailure.InvalidInput::class else SculkFailure.UnsupportedCapability::class
            (refused::class == expected) to "gave $refused"
        }
        results.verdict("a-setting-is-no-section-to-open") {
            val refused = both.map { ConfigAdmin(sculk, dialogs, menus, surfaces = listOf(it, ConfigAdminSurface.MENU).distinct()) }
                .map { it.show(player, settings, section = "title") }
            refused.all { it is SculkFailure.InvalidInput } to "gave $refused"
        }
        results.verdict("a-broken-item-for-an-absent-path-is-passed-over") {
            fun styled(path: String) = ConfigAdmin(
                sculk,
                dialogs,
                menus,
                surfaces = listOf(ConfigAdminSurface.MENU),
                menu = ConfigAdminMenuConfig(sections = mapOf(path to MenuItemConfig(material = "clokc"))),
            )
            val named = styled("title").show(player, settings)
            styled("nowhere").show(player, settings).getOrThrow()
            bot.await("WINDOW") { it.fields[2] == "shop.yml" }
            bot.closeWindow()
            (named is SculkFailure.InvalidInput) to "one for a setting there is gave $named"
        }
    }

    private companion object {
        // The editor's six-row chest: Save and Discard sit in the bottom row.
        const val SAVE = 49
        const val DISCARD = 53
    }
}
