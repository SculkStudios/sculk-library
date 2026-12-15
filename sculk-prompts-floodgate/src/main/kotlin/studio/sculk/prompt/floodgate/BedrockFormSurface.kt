package studio.sculk.prompt.floodgate

import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerQuitEvent
import studio.sculk.floodgate.BedrockPlayers
import studio.sculk.floodgate.bedrockPlayers
import studio.sculk.getOrNull
import studio.sculk.integration.IntegrationLoader
import studio.sculk.paper.PaperRuntime
import studio.sculk.prompt.ChoiceQuestion
import studio.sculk.prompt.ConfirmQuestion
import studio.sculk.prompt.PromptQuestion
import studio.sculk.prompt.PromptSurfaceAdapter
import studio.sculk.prompt.TextQuestion
import studio.sculk.task.Answer
import studio.sculk.task.AnswerOnce
import studio.sculk.text.Text
import studio.sculk.text.TypedText
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** A form asking for one line of text: [problem], when set, shows above the field. Every string is already in Bedrock's § format. */
internal class TextForm(val title: String, val problem: String?, val label: String, val initial: String)

/** A form with two buttons, [yes] first. */
internal class ConfirmForm(val title: String, val body: String, val yes: String, val no: String)

/** A form with one button per option, in order, under [content]; empty content shows none. */
internal class ChoiceForm(val title: String, val options: List<String>, val content: String = "")

/**
 * Bedrock forms sent to one player, without a Cumulus type in any signature, so the surface loads on servers
 * without Floodgate. Each call returns false when the form could not be sent; otherwise [answered] runs at most
 * once, on any thread, with the answer, or null when the player closed the form or it came back invalid.
 */
internal interface BedrockForms {
    fun text(player: UUID, form: TextForm, answered: (String?) -> Unit): Boolean

    fun confirm(player: UUID, form: ConfirmForm, answered: (Boolean?) -> Unit): Boolean

    fun choose(player: UUID, form: ChoiceForm, answered: (Int?) -> Unit): Boolean

    /** Closes the form [player] has open, if any. */
    fun close(player: UUID)
}

/**
 * Asks Bedrock players with Floodgate's forms, which their client draws natively; a Java player is
 * [PromptSurfaceAdapter.UNSUPPORTED] here, so the next surface asks them. [bedrock] is looked up on the first
 * question, once every plugin has enabled; null means Floodgate is missing or not enabled yet, and the lookup is
 * tried again once [retryNanos] of [now] have passed, so a Floodgate that enables late is found. A find is kept.
 * `Prompts` constructs it by name with the runtime and text, when this module is shaded.
 */
internal class BedrockFormSurface(
    private val bedrock: () -> Bedrock?,
    private val text: Text,
    private val now: () -> Long = System::nanoTime,
    private val retryNanos: Long = RETRY_NANOS,
) : PromptSurfaceAdapter {
    class Bedrock(val players: BedrockPlayers, val forms: BedrockForms)

    constructor(runtime: PaperRuntime, text: Text) : this(::load, text) {
        val listener = object : Listener {
            @EventHandler(priority = EventPriority.MONITOR)
            fun onQuit(event: PlayerQuitEvent) {
                left(event.player.uniqueId)
            }
        }
        runtime.plugin.server.pluginManager.registerEvents(listener, runtime.plugin)
        runtime.scope.resources.onClose {
            HandlerList.unregisterAll(listener)
            shutDown()
        }
    }

    // A find is kept for good; a miss is remembered until the retry interval passes. Races only repeat a lookup.
    @Volatile private var kept: Bedrock? = null

    @Volatile private var missedAt: Long? = null

    private fun found(): Bedrock? {
        kept?.let { return it }
        missedAt?.let { if (now() - it < retryNanos) return null }
        val looked = bedrock()
        if (looked == null) missedAt = now() else kept = looked
        return looked
    }

    // One open form per player: Bedrock shows one at a time, so a newer ask replaces the older.
    private val asking = ConcurrentHashMap<UUID, AnswerOnce<*>>()

    @Volatile private var closed = false

    override fun canAsk(question: PromptQuestion<*>): Boolean = !closed && found() != null

    override fun asksWithForms(player: Player): Boolean = !closed && formsFor(player) != null

    override suspend fun text(player: Player, question: TextQuestion): Answer<String> {
        val forms = formsFor(player) ?: return PromptSurfaceAdapter.UNSUPPORTED
        var typed = question.initial
        var problem: String? = null
        while (true) {
            val form = TextForm(
                title = legacy(question.title, question.values),
                problem = problem?.let { legacy(it, question.values + ("text" to typed)) },
                label = legacy(question.label, question.values),
                initial = typed,
            )
            typed = when (val answer = ask<String>(player, forms) { id, done -> forms.text(id, form, done) }) {
                is Answer.Given -> if (answer.value == question.initial) answer.value else TypedText.clean(answer.value)
                is Answer.Cancelled -> return answer
            }
            problem = question.problem(typed) ?: return Answer.Given(typed)
        }
    }

    override suspend fun confirm(player: Player, question: ConfirmQuestion): Answer<Boolean> {
        val forms = formsFor(player) ?: return PromptSurfaceAdapter.UNSUPPORTED
        val form = ConfirmForm(
            title = legacy(question.title, question.values),
            body = question.body?.let { legacy(it, question.values) }.orEmpty(),
            yes = legacy(question.yes, question.values),
            no = legacy(question.no, question.values),
        )
        return ask(player, forms) { id, done -> forms.confirm(id, form, done) }
    }

    override suspend fun choose(player: Player, question: ChoiceQuestion<*>): Answer<Int> {
        val forms = formsFor(player) ?: return PromptSurfaceAdapter.UNSUPPORTED
        val form = ChoiceForm(
            title = legacy(question.title, question.values),
            options = question.options.map { LEGACY.serialize(it.label) },
            content = question.body?.let { legacy(it, question.values) }.orEmpty(),
        )
        return when (val answer = ask<Int>(player, forms) { id, done -> forms.choose(id, form, done) }) {
            // Only a modified client answers a button the form never had; it is treated as closing the form.
            is Answer.Given -> if (answer.value in question.options.indices) answer else Answer.Cancelled(Answer.Reason.CLOSED)

            is Answer.Cancelled -> answer
        }
    }

    /** Ends [player]'s open form as they leave. */
    fun left(player: UUID) {
        asking.remove(player)?.cancel(Answer.Reason.LEFT)
    }

    /** Ends every open form as the runtime closes; nothing is asked here afterwards. */
    fun shutDown() {
        closed = true
        asking.values.forEach { it.cancel(Answer.Reason.SHUT_DOWN) }
        asking.clear()
    }

    private fun formsFor(player: Player): BedrockForms? {
        val found = found() ?: return null
        return found.forms.takeIf { found.players.isBedrock(player.uniqueId) }
    }

    private suspend fun <T : Any> ask(player: Player, forms: BedrockForms, send: (UUID, (T?) -> Unit) -> Boolean): Answer<T> {
        val id = player.uniqueId
        val asked = AnswerOnce<T>()
        asking.put(id, asked)?.cancel(Answer.Reason.REPLACED)
        return try {
            // Read after the ask is listed: a shutdown either finds it there and settles it, or is seen here.
            if (closed) return Answer.Cancelled(Answer.Reason.SHUT_DOWN)
            val sent = send(id) { value -> if (value == null) asked.cancel(Answer.Reason.CLOSED) else asked.answer(value) }
            if (!sent) asked.settle(PromptSurfaceAdapter.UNSUPPORTED)
            asked.await { forms.close(id) }
        } finally {
            asking.remove(id, asked)
        }
    }

    // Bedrock draws § codes only; Adventure turns a colour Bedrock cannot name into the nearest one.
    private fun legacy(template: String, values: Map<String, Any?>): String = LEGACY.serialize(text.render(template, values))

    companion object {
        private val LEGACY = LegacyComponentSerializer.legacySection()

        /** How long a Floodgate that was not there is taken as missing before it is looked up again: 30 seconds. */
        const val RETRY_NANOS: Long = 30_000_000_000L

        /** Floodgate's players and forms, or null when Floodgate is missing or has not enabled. */
        fun load(): Bedrock? {
            val players = bedrockPlayers().getOrNull() ?: return null
            val forms = IntegrationLoader.load(
                integration = "Floodgate",
                probe = "org.geysermc.cumulus.form.CustomForm",
                anchor = BedrockForms::class.java,
                adapter = "FloodgateForms",
                type = BedrockForms::class.java,
            ).getOrNull() ?: return null
            return Bedrock(players, forms)
        }
    }
}
