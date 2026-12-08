@file:OptIn(SculkExperimental::class)

package studio.sculk.itest.dialogs

import net.kyori.adventure.text.Component
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerCommandPreprocessEvent
import studio.sculk.annotation.SculkExperimental
import studio.sculk.dialog.DialogAfterAction
import studio.sculk.dialog.DialogCommand
import studio.sculk.dialog.Dialogs
import studio.sculk.dialog.dialog
import studio.sculk.getOrThrow
import studio.sculk.item.item
import studio.sculk.itest.bot.BotDriver
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** The checks of W4's dialog types, base fields and actions; skipped where dialogs do not exist. */
val NEW_CHECKS = listOf(
    "a-dialog-list-answers-once-through-its-entries",
    "server-links-dialog-shows-and-exits",
    "item-body-and-base-fields-reach-the-client",
    "link-copy-and-command-buttons-stay-on-the-client",
    "a-wizard-goes-back-and-refuses-a-forged-earlier-press",
)

/** Dialog lists, server links, item bodies, base fields, static actions and the back-stack, against a real client. */
class NewDialogChecks(private val dialogs: Dialogs, private val verdict: (String, () -> Pair<Boolean, String>) -> Unit) : Listener {
    private val answers = LinkedBlockingQueue<String>()
    private val commands = LinkedBlockingQueue<String>()

    private val kitA = dialog("Kit A") {
        externalTitle = "Starter"
        button("Pick A") { answer -> answers.put("A owned=${Bukkit.isOwnedByCurrentRegion(answer.player)}") }
    }
    private val kitB = dialog("Kit B") { button("Pick B") { answers.put("B") } }

    val list = dialog("Kits") {
        entry(kitA)
        entry(kitB)
        button("Done") { answers.put("done") }
        fallback { player -> player.sendMessage(Component.text("List fallback for ${player.name}")) }
    }

    val links = dialog("Links") {
        serverLinks()
        button("Back") { answers.put("links back") }
    }

    private val preview = dialog("Preview") {
        pause = false
        afterAction = DialogAfterAction.WAIT_FOR_RESPONSE
        externalTitle = "Peek"
        body("A sword.")
        item(item(Material.DIAMOND_SWORD), description = "Sharp")
        button("OK") { answers.put("preview") }
    }

    private val actions = dialog("Actions") {
        linkButton("Docs", "https://sculk.studio/docs")
        copyButton("Copy", "play.sculk.studio")
        commandButton("Run", DialogCommand.of("sculkcheck").withArgument("a \"b\" op SculkBot").getOrThrow())
        button("Close")
    }

    private val finish = dialog("Step two") {
        backButton("Back")
        button("Finish") { answers.put("finish") }
    }
    private val start = dialog("Step one") {
        showButton("Next", finish) { answers.put("next") }
        button("Quit")
    }

    // The command the run button sends, as the player typed it; cancelled so no unknown-command reply follows.
    @EventHandler
    fun onCommand(event: PlayerCommandPreprocessEvent) {
        if (!event.message.startsWith("/sculkcheck")) return
        event.isCancelled = true
        commands.put(event.message)
    }

    fun check(player: Player, bot: BotDriver) {
        verdict("a-dialog-list-answers-once-through-its-entries") {
            answers.clear()
            dialogs.show(player, list).getOrThrow()
            val shown = bot.await("DIALOG") { it.fields[0] == "Kits" }
            check(shown.fields[4] == "dialog_list" && shown.fields[5] == "Starter|Kit B" && shown.fields[1] == "Done") { "list $shown" }
            bot.openDialogEntry(0)
            bot.await("DIALOG") { it.fields[0] == "Kit A" }
            bot.answerDialog("Pick A")
            val first = answers.poll(15, TimeUnit.SECONDS)
            // The list and its entries are one showing: the list's exit, replayed after, runs nothing.
            bot.replayDialog("Done")
            val second = answers.poll(2, TimeUnit.SECONDS)
            (first == "A owned=true" && second == null) to "entry press gave '$first', then the replayed exit gave '$second'"
        }
        verdict("server-links-dialog-shows-and-exits") {
            answers.clear()
            dialogs.show(player, links).getOrThrow()
            val shown = bot.await("DIALOG") { it.fields[0] == "Links" }
            check(shown.fields[4] == "server_links" && shown.fields[1] == "Back") { "links $shown" }
            bot.answerDialog("Back")
            val seen = answers.poll(15, TimeUnit.SECONDS)
            (seen == "links back") to "exit gave '$seen'"
        }
        verdict("item-body-and-base-fields-reach-the-client") {
            answers.clear()
            dialogs.show(player, preview).getOrThrow()
            val shown = bot.await("DIALOG") { it.fields[0] == "Preview" }
            val ok = shown.fields[3] == "A sword.|item:minecraft:diamond_sword" &&
                shown.fields[6] == "pause=false after=wait_for_response external=Peek"
            bot.answerDialog("OK")
            val seen = answers.poll(15, TimeUnit.SECONDS)
            (ok && seen == "preview") to "dialog $shown, answer '$seen'"
        }
        verdict("link-copy-and-command-buttons-stay-on-the-client") {
            dialogs.show(player, actions).getOrThrow()
            bot.await("DIALOG") { it.fields[0] == "Actions" }
            bot.answerDialog("Docs")
            val url = bot.await("DIALOGACTION")
            bot.answerDialog("Copy")
            val copy = bot.await("DIALOGACTION")
            bot.answerDialog("Run")
            val run = bot.await("DIALOGACTION")
            val typed = commands.poll(15, TimeUnit.SECONDS)
            val ok = url.fields == listOf("open_url", "https://sculk.studio/docs") &&
                copy.fields == listOf("copy_to_clipboard", "play.sculk.studio") &&
                run.fields[0] == "run_command" &&
                typed == "/sculkcheck \"a \\\"b\\\" op SculkBot\""
            ok to "saw $url, $copy, $run, command '$typed'"
        }
        verdict("a-wizard-goes-back-and-refuses-a-forged-earlier-press") {
            answers.clear()
            dialogs.show(player, start).getOrThrow()
            bot.await("DIALOG") { it.fields[0] == "Step one" }
            bot.answerDialog("Next")
            bot.await("DIALOG") { it.fields[0] == "Step two" }
            check(answers.poll(15, TimeUnit.SECONDS) == "next") { "the first Next ran no handler" }
            // A forged press of step one's Next, which the client no longer shows.
            bot.replayDialog("Next")
            val forged = answers.poll(2, TimeUnit.SECONDS)
            val reshown = bot.sees("DIALOG", 1000) { it.fields[0] == "Step two" }
            bot.answerDialog("Back")
            bot.await("DIALOG") { it.fields[0] == "Step one" }
            bot.answerDialog("Next")
            bot.await("DIALOG") { it.fields[0] == "Step two" }
            val next = answers.poll(15, TimeUnit.SECONDS)
            bot.answerDialog("Finish")
            val done = answers.poll(15, TimeUnit.SECONDS)
            val ok = forged == null && !reshown && next == "next" && done == "finish"
            ok to "forged press ran '$forged' (reshown $reshown), then '$next', '$done'"
        }
    }
}
