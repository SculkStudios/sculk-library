package studio.sculk.testkit

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import studio.sculk.annotation.SculkStable
import studio.sculk.command.CommandDispatcher
import studio.sculk.command.CommandMessages
import studio.sculk.command.CommandResult
import studio.sculk.command.CommandSpec
import studio.sculk.command.Suggestion
import studio.sculk.text.Text
import java.nio.file.Files
import java.nio.file.Path
import kotlin.reflect.KClass

/**
 * Runs commands the way a server would, without one, and checks what happened in one chain:
 *
 * ```
 * val commands = CommandTester(pay, balance)
 * commands.run(steve, "pay Alex 5").succeeds().replies("Sent 5 coins to Alex.")
 * commands.suggest(steve, "pay ").contains("Alex")
 * ```
 *
 * Each check throws [AssertionError] with what was seen, so it works with any test framework.
 * Time-based middleware reads [clock].
 */
@SculkStable
public class CommandTester(
    vararg specs: CommandSpec,
    text: Text = Text.DEFAULT,
    messages: CommandMessages = CommandMessages.DEFAULT,
    public val clock: FakeClock = FakeClock(),
) {
    /** The dispatcher the checks run on; register more commands or error handlers here. */
    public val dispatcher: CommandDispatcher = CommandDispatcher(text, messages, clock).apply { specs.forEach(::register) }

    /** Runs [input] as [source] and records the outcome and the messages it sent [source] during the run. */
    public suspend fun run(source: FakeCommandSource, input: String): CommandRun {
        val before = source.messages.size
        val result = dispatcher.execute(source, input)
        return CommandRun(input, result, source.messages.drop(before))
    }

    /** The completions [source] sees having typed [input]. */
    public suspend fun suggest(source: FakeCommandSource, input: String): SuggestionCheck =
        SuggestionCheck(input, dispatcher.suggestions(source, input))
}

/** What one [CommandTester.run] did. Every check returns this run, so checks chain. */
@SculkStable
public class CommandRun internal constructor(
    public val input: String,
    public val result: CommandResult,
    /** The messages the sender received during the run, oldest first. */
    public val messages: List<Component>,
) {
    /** [messages] as plain text. */
    public val replies: List<String> get() = messages.map(plain::serialize)

    /** The run reached its executor, which finished without failing. */
    public fun succeeds(): CommandRun = check(result == CommandResult.Success || result is CommandResult.Handled) { "succeed" }

    /** The executor stopped with `fail`, saying [reason] when given. */
    public fun fails(reason: String? = null): CommandRun {
        check(result is CommandResult.Failed) { "fail" }
        val said = (result as CommandResult.Failed).reason.let(plain::serialize)
        return check(reason == null || said == reason) { "fail with \"$reason\", but it said \"$said\"" }
    }

    /** The outcome was a [type], such as `CommandResult.InvalidArgument::class`. */
    public fun <T : CommandResult> endsAs(type: KClass<T>): CommandRun =
        check(type.java.isInstance(result)) { "end as ${type.java.simpleName}" }

    /** The sender received exactly [lines], as plain text, in order. */
    public fun replies(vararg lines: String): CommandRun = check(replies == lines.toList()) { "reply ${lines.toList()}" }

    /** Some message the sender received contains [fragment]. */
    public fun repliesWith(fragment: String): CommandRun = check(replies.any { fragment in it }) { "reply with \"$fragment\"" }

    /** The sender received nothing. */
    public fun saysNothing(): CommandRun = check(messages.isEmpty()) { "say nothing" }

    private fun check(holds: Boolean, expectation: () -> String): CommandRun {
        if (!holds) throw AssertionError("Expected /$input to ${expectation()}, but it ended as $result and replied $replies.")
        return this
    }

    override fun toString(): String = "CommandRun(/$input -> $result)"

    private companion object {
        val plain: PlainTextComponentSerializer = PlainTextComponentSerializer.plainText()
    }
}

/** The completions from one [CommandTester.suggest]. Every check returns this, so checks chain. */
@SculkStable
public class SuggestionCheck internal constructor(public val input: String, suggestions: List<Suggestion>) {
    public val suggestions: List<Suggestion> = suggestions.toList()

    /** The completed words, in the order the client lists them. */
    public val texts: List<String> get() = suggestions.map { it.text }

    /** Each of [values] is offered, among others. */
    public fun contains(vararg values: String): SuggestionCheck = check(texts.containsAll(values.toList())) { "include ${values.toList()}" }

    /** Exactly [values] are offered, in this order. */
    public fun exactly(vararg values: String): SuggestionCheck = check(texts == values.toList()) { "be exactly ${values.toList()}" }

    /** None of [values] is offered. */
    public fun excludes(vararg values: String): SuggestionCheck = check(values.none { it in texts }) { "exclude ${values.toList()}" }

    /** [value] is offered with [tooltip] as its plain-text tooltip. */
    public fun withTooltip(value: String, tooltip: String): SuggestionCheck {
        val shown = suggestions.firstOrNull { it.text == value }?.tooltip?.let(PlainTextComponentSerializer.plainText()::serialize)
        return check(shown == tooltip) { "offer $value with the tooltip \"$tooltip\", not \"$shown\"" }
    }

    private fun check(holds: Boolean, expectation: () -> String): SuggestionCheck {
        if (!holds) throw AssertionError("Expected the completions for \"$input\" to ${expectation()}; they were $texts.")
        return this
    }
}

/**
 * Compares [spec]'s [CommandSpec.tree] with the snapshot at [snapshot], so a change to the tree
 * shows up in review. A missing snapshot is written and the check passes; with the system property
 * `sculk.updateSnapshots` set to `true`, a differing one is rewritten instead of failing.
 */
@SculkStable
public fun assertTreeSnapshot(spec: CommandSpec, snapshot: Path) {
    val tree = spec.tree()
    if (Files.notExists(snapshot) || System.getProperty("sculk.updateSnapshots") == "true") {
        snapshot.parent?.let(Files::createDirectories)
        Files.writeString(snapshot, tree)
        return
    }
    val expected = Files.readString(snapshot).replace("\r\n", "\n")
    if (expected != tree) {
        throw AssertionError(
            "The tree of /${spec.name} differs from $snapshot; run with -Dsculk.updateSnapshots=true if the change is intended.\n" +
                "Expected:\n$expected\nActual:\n$tree",
        )
    }
}
