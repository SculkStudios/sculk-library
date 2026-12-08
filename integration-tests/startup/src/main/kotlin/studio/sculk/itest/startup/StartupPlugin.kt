@file:OptIn(studio.sculk.annotation.SculkExperimental::class)

package studio.sculk.itest.startup

import io.papermc.paper.registry.RegistryKey
import org.bukkit.Material
import org.bukkit.plugin.java.JavaPlugin
import studio.sculk.advancement.Advancements
import studio.sculk.chat.Chat
import studio.sculk.command.command
import studio.sculk.command.paper.commands
import studio.sculk.dialog.Dialogs
import studio.sculk.effect.Effects
import studio.sculk.entity.Entities
import studio.sculk.inventory.Menus
import studio.sculk.item.item
import studio.sculk.loot.Loot
import studio.sculk.npc.Npcs
import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.Sculk
import studio.sculk.placeholder.PlaceholderRegistry
import studio.sculk.presentation.Huds
import studio.sculk.prompt.Prompts
import studio.sculk.recipe.Recipes
import studio.sculk.registry.Registries
import studio.sculk.scene.Scenes
import studio.sculk.text.Text
import studio.sculk.world.Worlds
import java.io.File
import java.lang.management.ManagementFactory

/**
 * What a plugin built on every Paper module of Sculk (sculk-paper-all) pays at enable: attaching the runtime,
 * then the first call into each module, each timed and with the classes it loaded counted. This plugin is the
 * first Sculk code the JVM runs, so every number is cold, as on a server's start. Writes `results.properties`
 * and stops the server.
 */
class StartupPlugin : JavaPlugin() {
    private val steps = LinkedHashMap<String, String>()
    private val classes = ManagementFactory.getClassLoadingMXBean()

    override fun onEnable() {
        val begin = System.nanoTime()
        val loaded = classes.totalLoadedClassCount
        val runtime = step("attach") { Sculk.attach(this) }
        modules(runtime)
        val total = (System.nanoTime() - begin) / 1_000
        steps["total"] = "PASS: $total µs, ${classes.totalLoadedClassCount - loaded} classes loaded"
        logger.info("Sculk startup: ${steps["total"]}")
        // The first global tick runs once the server has started; the runtime closes with the plugin.
        server.globalRegionScheduler.run(this) {
            dataFolder.mkdirs()
            File(dataFolder, "results.properties").writeText(steps.entries.joinToString("\n", postfix = "\n") { (key, value) -> "$key=$value" })
            runtime.close()
            server.shutdown()
        }
    }

    private fun modules(runtime: PaperRuntime) {
        step("text") { Text.DEFAULT.render("<primary>Hello <secondary><name>", "name" to "Steve") }
        val placeholders = step("placeholders") { PlaceholderRegistry(runtime.scope).also { it.global("startup:online") { 1 } } }
        step("huds") { Huds(runtime, placeholders) }
        step("menus") { Menus(runtime) }
        step("scenes") { Scenes(runtime, placeholders) }
        step("npcs") { Npcs(runtime) }
        step("chat") { Chat(runtime) }
        step("commands") { runtime.commands().register(command("startup") { executes { } }) }
        step("dialogs") { Dialogs(runtime) }
        step("prompts") { Prompts(runtime) }
        step("effects") { Effects(runtime) }
        step("entities") { Entities(runtime) }
        step("worlds") { Worlds(runtime) }
        step("recipes") { Recipes(runtime) }
        step("loot") { Loot(runtime) }
        step("advancements") { Advancements(runtime) }
        step("items") { item(Material.DIAMOND_SWORD) { name = "<primary>Blade" }.create() }
        step("registry") { Registries.parse(RegistryKey.ITEM, "diamond_sword") }
    }

    private fun <T> step(name: String, action: () -> T): T {
        val loaded = classes.totalLoadedClassCount
        val start = System.nanoTime()
        val result = action()
        steps[name] = "PASS: ${(System.nanoTime() - start) / 1_000} µs, ${classes.totalLoadedClassCount - loaded} classes loaded"
        return result
    }
}
