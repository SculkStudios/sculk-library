package studio.sculk.codegen

import studio.sculk.annotation.SculkExperimental

/**
 * Declares the class or object as one command, [name] with [aliases], built from its [Executes] and
 * [Subcommand] functions by `sculk-codegen-ksp` into the `CommandSpec` that `command(name) { }`
 * builds. [description] is shown in help; [help] adds `help [page]` as the DSL's `help()` does.
 *
 * The processor writes `sculkCommand(handler)` beside the class and `generatedCommands(...)` for the
 * whole compilation; a mistake in the declaration fails the build and names the declaration.
 */
@SculkExperimental
@MustBeDocumented
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.SOURCE)
public annotation class Command(val name: String, val aliases: Array<String> = [], val description: String = "", val help: Boolean = false)

/**
 * Runs the function when input ends after the command's name and the function's arguments. Its
 * first parameter may be the context: `CommandContext` runs it for every sender, `PlayerContext` for
 * players and `EntityContext` for entities, as `executes`, `player` and `entity` do. Every other
 * parameter is an argument, in order.
 */
@SculkExperimental
@MustBeDocumented
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.SOURCE)
public annotation class Executes

/**
 * Runs the function after the words of [path], such as `"kit give"`, and the function's arguments,
 * as nested `literal` blocks do. [aliases] lead to the last word; [description] describes it in help.
 * Parameters are read as [Executes] reads them.
 */
@SculkExperimental
@MustBeDocumented
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.SOURCE)
public annotation class Subcommand(val path: String, val aliases: Array<String> = [], val description: String = "")

/**
 * The permission node needed to see and use the command, on a [Command] class, or the subcommand,
 * on a [Subcommand] function: lower-case words separated by dots, such as `economy.pay`.
 */
@SculkExperimental
@MustBeDocumented
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.SOURCE)
public annotation class Permission(val node: String)

/**
 * Lets each sender run the command or subcommand once per [duration], written as Kotlin's `Duration`
 * parses it (`5s`, `1h 30m`); senders with the [bypass] permission are never held.
 */
@SculkExperimental
@MustBeDocumented
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.SOURCE)
public annotation class Cooldown(val duration: String, val bypass: String = "")

/**
 * Names the argument [name] in place of the parameter's name, which is otherwise used in kebab case
 * (`targetPlayer` is `<target-player>`), and describes it in help with [description].
 */
@SculkExperimental
@MustBeDocumented
@Target(AnnotationTarget.VALUE_PARAMETER)
@Retention(AnnotationRetention.SOURCE)
public annotation class Arg(val name: String = "", val description: String = "")

/**
 * Bounds a numeric or duration argument: [min] and [max] are written as the argument's type reads
 * them (`0.01`, `100`, `30s`); an empty bound leaves that side open. Checked at build time.
 */
@SculkExperimental
@MustBeDocumented
@Target(AnnotationTarget.VALUE_PARAMETER)
@Retention(AnnotationRetention.SOURCE)
public annotation class Range(val min: String = "", val max: String = "")

/** A `String` argument read as one word, the default, at most [maxLength] long and matching [pattern] in full when given. */
@SculkExperimental
@MustBeDocumented
@Target(AnnotationTarget.VALUE_PARAMETER)
@Retention(AnnotationRetention.SOURCE)
public annotation class Word(val maxLength: Int = Int.MAX_VALUE, val pattern: String = "")

/** A `String` argument read as a word or as quoted text, at most [maxLength] long and matching [pattern] in full when given. */
@SculkExperimental
@MustBeDocumented
@Target(AnnotationTarget.VALUE_PARAMETER)
@Retention(AnnotationRetention.SOURCE)
public annotation class Quotable(val maxLength: Int = Int.MAX_VALUE, val pattern: String = "")

/** A `String` argument that takes the rest of the input, at most [maxLength] long; it must be the last argument. */
@SculkExperimental
@MustBeDocumented
@Target(AnnotationTarget.VALUE_PARAMETER)
@Retention(AnnotationRetention.SOURCE)
public annotation class Greedy(val maxLength: Int = Int.MAX_VALUE)

/**
 * Reads the parameter as a flag after the arguments: a `Boolean` is a presence flag, `--name`; a
 * nullable value of a one-word type is a value flag, `--name value`, null when left out. [short] is
 * an optional one-letter form, `-s`; [description] is shown in help.
 */
@SculkExperimental
@MustBeDocumented
@Target(AnnotationTarget.VALUE_PARAMETER)
@Retention(AnnotationRetention.SOURCE)
public annotation class Flag(val short: String = "", val description: String = "")
