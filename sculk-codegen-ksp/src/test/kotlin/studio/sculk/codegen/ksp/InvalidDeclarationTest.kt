package studio.sculk.codegen.ksp

import com.google.devtools.ksp.impl.KotlinSymbolProcessing
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Every declaration the DSL would refuse at run time fails the build instead, naming the declaration and its line. */
class InvalidDeclarationTest {
    // Explicit, as an author writes them: studio.sculk.command has a Cooldown class of its own.
    private val imports = listOf("studio.sculk.codegen.*", "studio.sculk.command.CommandContext", "studio.sculk.command.PlayerContext")
        .joinToString("", postfix = "\n") { "import $it\n" }

    private fun assertRefused(expected: String, source: String, options: Map<String, String> = emptyMap()) {
        val result = ksp(mapOf("Source.kt" to "$imports${source.trimIndent()}"), options)
        assertEquals(KotlinSymbolProcessing.ExitCode.PROCESSING_ERROR, result.exit, "errors: ${result.errors}")
        assertTrue(result.errors.any { expected in it }, "expected an error containing '$expected', got ${result.errors}")
        // Kotlin's own errors, such as an unresolved reference, carry their file and line in the message.
        assertTrue(
            result.errors.all { "(line " in it || ".kt:" in it || "KSP option" in it },
            "every error points at its declaration: ${result.errors}",
        )
    }

    private fun command(body: String) = "@Command(\"test\")\nclass Test {\n${body.trimIndent()}\n}"

    @Test
    fun `a parameter type no argument reads is refused with the types that are`() =
        assertRefused("<file> has type java.io.File, which no argument reads", command("@Executes fun run(file: java.io.File) = Unit"))

    @Test
    fun `a parameter type that does not resolve is refused`() =
        assertRefused("the type of 'thing' cannot be resolved", command("@Executes fun run(thing: Missing) = Unit"))

    @Test
    fun `a parameter with a default value is refused, since generated code cannot read it`() =
        assertRefused("'count' has a default value", command("@Executes fun run(count: Int = 1) = Unit"))

    @Test
    fun `a vararg parameter is refused`() =
        assertRefused("the vararg parameter 'words'", command("@Executes fun run(vararg words: String) = Unit"))

    @Test
    fun `an argument name that is not lower case is refused`() =
        assertRefused("argument name 'Bad Name'", command("@Executes fun run(@Arg(\"Bad Name\") value: String) = Unit"))

    @Test
    fun `two arguments of one function with the same name are refused`() = assertRefused(
        "two parameters are both named <a>",
        command("@Executes fun run(@Arg(\"a\") one: String, @Arg(\"a\") two: String) = Unit"),
    )

    @Test
    fun `an argument after a greedy one is refused`() = assertRefused(
        "nothing can follow the greedy argument <text>",
        command("@Executes fun run(@Greedy text: String, more: String) = Unit"),
    )

    @Test
    fun `flags after a greedy argument are refused`() = assertRefused(
        "flags cannot follow the greedy argument <text>",
        command("@Executes fun run(@Greedy text: String, @Flag quiet: Boolean) = Unit"),
    )

    @Test
    fun `a required argument after an optional one is refused`() =
        assertRefused("the required <b> follows the optional <a>", command("@Executes fun run(a: String?, b: String) = Unit"))

    @Test
    fun `a range on a string is refused`() = assertRefused(
        "@Range applies to numbers and durations, but <name> is a String",
        command("@Executes fun run(@Range(\"1\") name: String) = Unit"),
    )

    @Test
    fun `a range on a type without order is refused`() = assertRefused(
        "@Range applies to numbers and durations, but <id> is java.util.UUID",
        command("@Executes fun run(@Range(\"1\") id: java.util.UUID) = Unit"),
    )

    @Test
    fun `a range bound the type cannot read is refused`() = assertRefused(
        "@Range bound 'lots' of <count> is not a valid Int",
        command("@Executes fun run(@Range(max = \"lots\") count: Int) = Unit"),
    )

    @Test
    fun `a range whose minimum is above its maximum is refused`() = assertRefused(
        "<wait> has @Range min 2h above max 1h",
        command("@Executes fun run(@Range(\"2h\", \"1h\") wait: kotlin.time.Duration) = Unit"),
    )

    @Test
    fun `two ways of reading one string are refused`() =
        assertRefused("<text> has @Word and @Greedy", command("@Executes fun run(@Word @Greedy text: String) = Unit"))

    @Test
    fun `a string shape on another type is refused`() =
        assertRefused("@Greedy applies to a String, but <count> is kotlin.Int", command("@Executes fun run(@Greedy count: Int) = Unit"))

    @Test
    fun `a pattern that is not a regular expression is refused`() = assertRefused(
        "the pattern of <code> is not a valid regular expression",
        command("@Executes fun run(@Word(pattern = \"[a-\") code: String) = Unit"),
    )

    @Test
    fun `a maximum length below one is refused`() =
        assertRefused("<code> has maxLength 0", command("@Executes fun run(@Quotable(maxLength = 0) code: String) = Unit"))

    @Test
    fun `a short flag that is not one letter is refused`() =
        assertRefused("the short form of --quiet is 'qq'", command("@Executes fun run(@Flag(short = \"qq\") quiet: Boolean) = Unit"))

    @Test
    fun `a value flag whose parameter cannot be null is refused`() = assertRefused(
        "the value flag --count may be left out, so its parameter must be nullable",
        command("@Executes fun run(@Flag count: Int) = Unit"),
    )

    @Test
    fun `a value flag of a type that reads more than one word is refused`() =
        assertRefused("the value flag --at has type java.io.File", command("@Executes fun run(@Flag at: java.io.File?) = Unit"))

    @Test
    fun `a context anywhere but first is refused`() =
        assertRefused("the context must be the first parameter", command("@Executes fun run(name: String, context: CommandContext) = Unit"))

    @Test
    fun `a nullable context is refused`() =
        assertRefused("the context parameter cannot be nullable", command("@Executes fun run(context: PlayerContext?) = Unit"))

    @Test
    fun `a private command function is refused`() =
        assertRefused("Test.run: the function must be public or internal", command("@Executes private fun run() = Unit"))

    @Test
    fun `a command function with type parameters is refused`() =
        assertRefused("cannot have type parameters", command("@Executes fun <T> run() = Unit"))

    @Test
    fun `an extension command function is refused`() =
        assertRefused("cannot be an extension", command("@Executes fun CommandContext.run() = Unit"))

    @Test
    fun `executes and subcommand on one function are refused`() =
        assertRefused("use @Executes or @Subcommand, not both", command("@Executes @Subcommand(\"a\") fun run() = Unit"))

    @Test
    fun `a subcommand without a path is refused`() =
        assertRefused("@Subcommand needs a path", command("@Subcommand(\" \") fun run() = Unit"))

    @Test
    fun `a command function outside a command class is refused`() =
        assertRefused("run: @Executes belongs in a class annotated @Command", "class Loose { @Executes fun run() = Unit }")

    @Test
    fun `a permission on the command's own function is refused in favour of the class`() =
        assertRefused("put @Permission for the command on its class", command("@Executes @Permission(\"a.b\") fun run() = Unit"))

    @Test
    fun `a permission that is not a node is refused`() = assertRefused(
        "permission 'Economy Pay' must be lower-case words",
        "@Command(\"pay\") @Permission(\"Economy Pay\") class Pay { @Executes fun run() = Unit }",
    )

    @Test
    fun `a command without a permission is refused when the option requires one`() = assertRefused(
        "every command needs @Permission",
        command("@Executes fun run() = Unit"),
        mapOf(CodegenOptions.REQUIRE_PERMISSION to "true"),
    )

    @Test
    fun `an option value that is not a boolean is refused`() = assertRefused(
        "KSP option sculk.codegen.requirePermission is 'yes'",
        command("@Executes fun run() = Unit"),
        mapOf(CodegenOptions.REQUIRE_PERMISSION to "yes"),
    )

    @Test
    fun `a command name that is not one lower-case word is refused`() =
        assertRefused("command word 'Pay'", "@Command(\"Pay\") class Pay { @Executes fun run() = Unit }")

    @Test
    fun `a name repeated among a command's aliases is refused`() =
        assertRefused("'pay' is given twice", "@Command(\"pay\", aliases = [\"pay\"]) class Pay { @Executes fun run() = Unit }")

    @Test
    fun `a command class without functions is refused`() =
        assertRefused("needs at least one @Executes or @Subcommand function", "@Command(\"pay\") class Pay")

    @Test
    fun `a private command class is refused`() =
        assertRefused("a @Command class must be public or internal", "@Command(\"pay\") private class Pay { @Executes fun run() = Unit }")

    @Test
    fun `a generic command class is refused`() =
        assertRefused("a @Command class cannot have type parameters", "@Command(\"pay\") class Pay<T> { @Executes fun run() = Unit }")

    @Test
    fun `two commands with the same label are refused`() = assertRefused(
        "'/pay' is also declared by Pay",
        "@Command(\"pay\") class Pay { @Executes fun run() = Unit }\n@Command(\"send\", aliases = [\"pay\"]) class Send { @Executes fun run() = Unit }",
    )

    @Test
    fun `two functions for the same senders at the same input are refused`() = assertRefused(
        "Test.b and Test.a both run for the same senders",
        command("@Executes fun a(c: CommandContext) = Unit\n@Executes fun b() = Unit"),
    )

    @Test
    fun `two functions reading different arguments at one position are refused`() = assertRefused(
        "<count> and <name> of Test.a would both read position 1 after /test",
        command("@Executes fun a(name: String) = Unit\n@Executes fun b(c: PlayerContext, count: Int) = Unit"),
    )

    @Test
    fun `one argument declared differently by two functions of a subcommand is refused`() = assertRefused(
        "<count> is declared differently here than in Test.a",
        command("@Executes fun a(@Range(\"1\") count: Int) = Unit\n@Executes fun b(c: PlayerContext, count: Int) = Unit"),
    )

    @Test
    fun `one subcommand given two permissions is refused`() = assertRefused(
        "give the same subcommand different @Permission",
        command(
            "@Subcommand(\"x\") @Permission(\"a\") fun a() = Unit\n@Subcommand(\"x\") @Permission(\"b\") fun b(c: PlayerContext) = Unit",
        ),
    )

    @Test
    fun `two subcommands reached by one word are refused`() = assertRefused(
        "'g' after /test leads to both 'give' and 'grant'",
        command("@Subcommand(\"give\", aliases = [\"g\"]) fun a() = Unit\n@Subcommand(\"grant\", aliases = [\"g\"]) fun b() = Unit"),
    )

    @Test
    fun `generated help beside a help subcommand is refused`() = assertRefused(
        "help = true adds the subcommand 'help'",
        "@Command(\"pay\", help = true) class Pay { @Subcommand(\"help\") fun help() = Unit }",
    )

    @Test
    fun `two flags of one handler cannot share a short name`() = assertRefused(
        "-q is declared twice",
        command("@Executes fun run(@Flag(short = \"q\") quiet: Boolean, @Flag(short = \"q\") quick: Int?) = Unit"),
    )

    @Test
    fun `flags before arguments another function reads are refused`() = assertRefused(
        "flags come after every argument of /test",
        command("@Executes fun a(@Flag quiet: Boolean) = Unit\n@Executes fun b(c: PlayerContext, name: String) = Unit"),
    )

    @Test
    fun `a cooldown that is not a duration is refused`() =
        assertRefused("@Cooldown duration 'soon'", "@Command(\"pay\") @Cooldown(\"soon\") class Pay { @Executes fun run() = Unit }")

    @Test
    fun `a suspending listen handler for a cancellable event is refused, since cancelling after suspending does nothing`() = assertRefused(
        "@Listen cannot suspend: Buy is cancellable",
        "class Buy : studio.sculk.event.Cancellable { override var isCancelled = false }\n" +
            "class Shop { @Listen suspend fun on(event: Buy) = Unit }",
    )

    @Test
    fun `a suspending listen handler is refused in favour of observe`() = assertRefused(
        "@Listen runs on the thread firing the event and cannot suspend; use @Observe",
        "class Shop { @Listen suspend fun on(event: String) = Unit }",
    )

    @Test
    fun `an event handler without exactly one parameter is refused`() =
        assertRefused("takes exactly one parameter, the event, but has 2", "class Shop { @Listen fun on(a: String, b: String) = Unit }")

    @Test
    fun `a nullable event parameter is refused`() =
        assertRefused("the event parameter cannot be nullable", "class Shop { @Observe fun on(event: String?) = Unit }")

    @Test
    fun `a generic event type is refused`() =
        assertRefused("the event type kotlin.collections.List is generic", "class Shop { @Listen fun on(event: List<String>) = Unit }")

    @Test
    fun `listen and observe on one function are refused`() =
        assertRefused("use @Listen or @Observe, not both", "class Shop { @Listen @Observe fun on(event: String) = Unit }")

    @Test
    fun `an event handler outside a class is refused`() =
        assertRefused("on: an event handler belongs in a class or an object", "@Listen fun on(event: String) = Unit")

    @Test
    fun `a private event handler is refused`() =
        assertRefused("Shop.on: the handler must be public or internal", "class Shop { @Listen private fun on(event: String) = Unit }")

    @Test
    fun `a private class with event handlers is refused`() = assertRefused(
        "Shop: a class with event handlers must be public or internal",
        "private class Shop { @Listen fun on(event: String) = Unit }",
    )
}
