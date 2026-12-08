@file:OptIn(SculkExperimental::class)

package studio.sculk.itest.chat

import studio.sculk.paper.Sculk
import net.kyori.adventure.text.Component
import org.bukkit.Bukkit
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerJoinEvent
import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import studio.sculk.chat.Chat
import studio.sculk.chat.ChatChannel
import studio.sculk.chat.ChatFormat
import studio.sculk.chat.FilterResult
import studio.sculk.paper.ClickCallbacks
import studio.sculk.text.ClickCallbacks
import studio.sculk.execution.SculkScope
import studio.sculk.itest.bot.BotDriver
import studio.sculk.itest.bot.BotEvent
import studio.sculk.itest.harness.Scenarios
import studio.sculk.paper.SculkPaperPlugin
import studio.sculk.permission.Permission
import studio.sculk.text.CallbackOptions
import studio.sculk.text.onClick
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Two real clients chat through sculk-chat: per-viewer formats in signed-chat packets, a permission
 * channel, a mention, a blocking filter, an injection attempt, and callback clicks pressed by the
 * right and the wrong player. Writes `results.properties` and stops the server.
 */
class ChatCheckPlugin : SculkPaperPlugin(), Listener {
    private val results = Scenarios()
    private val joined = ConcurrentHashMap<String, CompletableFuture<Player>>()
    private val staff = Permission("itest.staff")

    override suspend fun start() {
        val format = ChatFormat { _, viewer -> if (viewer?.hasPermission(staff.node) == true) "[S] <sender_name>: <message>" else "<sender_name>: <message>" }
        val owner = Sculk.attach(this).also { sculk.scope.resources.onClose(it::close) }
        val scope = owner.scope
        val chat = Chat(
            owner,
            defaultChannel = ChatChannel("global", format),
            channels = listOf(ChatChannel("staff", ChatFormat.of("[Staff] <sender_name>: <message>"), read = staff, speak = staff, autoJoin = false)),
        )
        chat.filter({ input -> if ("forbidden" in input.text) FilterResult.Block("Not that word.") else FilterResult.Allow })
        val clicks = ClickCallbacks(owner)
        server.pluginManager.registerEvents(this, this)
        server.globalRegionScheduler.runDelayed(this, { thread(name = "chat-check") { check(chat, clicks, scope) } }, 20)
    }

    @EventHandler
    fun onJoin(event: PlayerJoinEvent) {
        future(event.player.name).complete(event.player)
    }

    private fun future(name: String): CompletableFuture<Player> = joined.computeIfAbsent(name) { CompletableFuture() }

    private fun check(chat: Chat, clicks: ClickCallbacks, scope: SculkScope) {
        try {
            BotDriver("SculkBot", server.port).use { bot ->
                bot.await("JOINED", 60)
                val player = future("SculkBot").get(30, TimeUnit.SECONDS)
                BotDriver("Viewer", server.port).use { viewer ->
                    viewer.await("JOINED", 60)
                    val viewerPlayer = future("Viewer").get(30, TimeUnit.SECONDS)
                    onPlayer(player) { player.addAttachment(this, staff.node, true) }
                    checks(chat, clicks, scope, bot, viewer, player, viewerPlayer)
                }
            }
        } catch (failure: Throwable) {
            results.putIfAbsent("each-viewer-sees-their-own-format-in-player-chat", "FAIL: ${failure::class.simpleName}: ${failure.message}")
        }
        dataFolder.mkdirs()
        results.write(File(dataFolder, "results.properties"))
        server.globalRegionScheduler.run(this) { server.shutdown() }
    }

    private fun checks(chat: Chat, clicks: ClickCallbacks, scope: SculkScope, bot: BotDriver, viewer: BotDriver, player: Player, other: Player) {
        results.verdict("each-viewer-sees-their-own-format-in-player-chat") {
            bot.chat("hello format")
            val own = bot.await("PLAYERCHAT") { "hello format" in it.fields[0] }
            val seen = viewer.await("PLAYERCHAT") { "hello format" in it.fields[0] }
            (own.fields[0] == "[S] SculkBot: hello format" && seen.fields[0] == "SculkBot: hello format") to "sender saw $own, viewer saw $seen"
        }
        results.verdict("a-channel-reaches-only-its-readers") {
            check(chat.join(other.uniqueId, "staff") is SculkFailure.InvalidInput) { "a player without the permission joined" }
            check(chat.focus(player.uniqueId, "staff") is studio.sculk.SculkResult.Success) { "the staff member could not focus staff" }
            bot.chat("staff only")
            val own = bot.await("PLAYERCHAT") { "staff only" in it.fields[0] }
            val leaked = viewer.sees("PLAYERCHAT", 2_000) { "staff only" in it.fields[0] }
            chat.focus(player.uniqueId, "global")
            (own.fields[0] == "[Staff] SculkBot: staff only" && !leaked) to "sender saw $own, leaked to viewer: $leaked"
        }
        results.verdict("a-mention-is-highlighted-and-heard-by-the-mentioned-player-alone") {
            val ping: (BotEvent) -> Boolean = { "experience_orb" in it.fields[0].lowercase() }
            val pingsBefore = viewer.count("SOUND", ping)
            bot.chat("hi @viewer")
            val own = bot.await("PLAYERCHAT") { "hi @viewer" in it.fields[0] }
            val seen = viewer.await("PLAYERCHAT") { "hi @viewer" in it.fields[0] }
            // Paper 26.4 sends the mention sound before the chat line, so the wait above may have passed it.
            val heard = viewer.count("SOUND", ping) > pingsBefore || viewer.sees("SOUND", 30_000, ping)
            val ok = heard && seen.fields[0] == "SculkBot: hi @viewer" && seen.fields.getOrElse(1) { "" } == "@viewer" &&
                own.fields.getOrElse(1) { "" }.isEmpty()
            ok to "viewer saw $seen and heard $heard, sender saw $own"
        }
        results.verdict("a-blocking-filter-stops-the-message-and-tells-the-sender") {
            bot.chat("this is forbidden")
            val told = bot.await("CHAT") { it.fields[0] == "Not that word." }
            val leaked = viewer.sees("PLAYERCHAT", 2_000) { "forbidden" in it.fields[0] }
            !leaked to "sender was told $told, leaked to viewer: $leaked"
        }
        results.verdict("an-injection-attempt-renders-as-literal-text") {
            val attempt = "<click:run_command:/op SculkBot>free</click> &cred <hover:show_text:x>h"
            viewer.skipPending()
            bot.chat(attempt)
            val seen = viewer.await("PLAYERCHAT") { "free" in it.fields[0] }
            val clickable = viewer.sees("CHATCLICK", 1_500)
            (seen.fields[0] == "SculkBot: $attempt" && !clickable && !other.isOp) to "viewer saw $seen, clickable: $clickable"
        }
        val ran = LinkedBlockingQueue<String>()
        results.verdict("a-callback-click-runs-once-for-its-player") {
            val click = clicks.register(CallbackOptions(uses = 1, player = player.uniqueId), scope.resources) { context ->
                ran.put("${context.player} owned=${Bukkit.isOwnedByCurrentRegion(context.audience as Player)}")
            }
            bot.skipPending()
            player.sendMessage(Component.text("[Accept]").onClick(click.action))
            val shown = bot.await("CHATCLICK")
            press(bot, shown)
            val first = ran.poll(10, TimeUnit.SECONDS)
            press(bot, shown)
            val second = ran.poll(2, TimeUnit.SECONDS)
            (first == "${player.uniqueId} owned=true" && second == null && !click.isActive) to "first $first, second $second, via $shown"
        }
        results.verdict("a-forged-press-for-another-player-runs-nothing") {
            ran.clear()
            val click = clicks.register(CallbackOptions(uses = 1, player = other.uniqueId), scope.resources) { context -> ran.put("${context.player}") }
            viewer.skipPending()
            other.sendMessage(Component.text("[Claim]").onClick(click.action))
            val shown = viewer.await("CHATCLICK")
            press(bot, shown)
            val forged = ran.poll(2, TimeUnit.SECONDS)
            press(viewer, shown)
            val real = ran.poll(10, TimeUnit.SECONDS)
            (forged == null && real == "${other.uniqueId}") to "forged ran $forged, the owner's press ran $real"
        }
        results.verdict("an-unsigned-message-refuses-deletion") {
            val record = chat.recent().last()
            val deleted = chat.delete(record)
            (!record.signed && deleted is SculkFailure.UnsupportedCapability) to "record $record, delete gave $deleted"
        }
    }

    // A keyed custom click (1.21.7+) goes back as that key; Adventure's callback (1.21.4) is a command.
    // Paper makes a new Adventure callback live at its next tick, so a press as fast as the bot's waits like a player's.
    private fun press(driver: BotDriver, shown: BotEvent) {
        Thread.sleep(HUMAN_DELAY_MILLIS)
        when (shown.fields[0]) {
            "custom" -> driver.customClick(shown.fields[1])
            "run_command" -> driver.command(shown.fields[1])
            else -> error("unexpected click $shown")
        }
    }

    private fun <T> onPlayer(player: Player, block: () -> T): T {
        val done = CompletableFuture<T>()
        player.scheduler.run(this, { done.complete(block()) }, null)
        return done.get(10, TimeUnit.SECONDS)
    }

    private companion object {
        const val HUMAN_DELAY_MILLIS = 250L
    }
}
