package studio.sculk.itest.harness

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Collections
import java.util.TreeMap

/** A check that cannot be made on this server, which is not a failure of the code under test: recorded as `SKIP`. */
class SkipScenario(message: String) : Exception(message)

/** `PASS` when [condition] holds, otherwise `FAIL: ` and [detail]. */
fun passIf(condition: Boolean, detail: () -> String): String = if (condition) "PASS" else "FAIL: ${detail()}"

/**
 * Each scenario's outcome by name: `PASS`, `SKIP: why` or `FAIL: why`; the build's verifier fails on
 * anything else. Safe to record from any thread. With [passDetail], a passing verdict keeps its detail
 * as `PASS (detail)`; with [trace], a failed `scenario` records the first frames of its root cause. The
 * suspending recorders live in `SuspendingScenarios.kt`, so a suite without coroutines never loads them.
 */
class Scenarios private constructor(
    private val outcomes: MutableMap<String, String>,
    private val passDetail: Boolean,
    private val trace: Boolean,
) : MutableMap<String, String> by outcomes {
    constructor(passDetail: Boolean = false, trace: Boolean = false) : this(Collections.synchronizedSortedMap(TreeMap()), passDetail, trace)

    /** Records [block]'s verdict as [name]; a [SkipScenario] is a skip and any other throwable a failure. */
    fun verdict(name: String, block: () -> Pair<Boolean, String>) {
        outcomes[name] = try {
            outcome(block())
        } catch (skip: SkipScenario) {
            "SKIP: ${skip.message}"
        } catch (failure: Throwable) {
            "FAIL: ${describe(failure)}"
        }
    }

    /** Writes every outcome to [file], replacing it whole, so the verifier never reads half a file. */
    fun write(file: File) = write(file.toPath())

    /** Writes every outcome to [path], replacing it whole, so the verifier never reads half a file. */
    fun write(path: Path) {
        val snapshot = synchronized(outcomes) { TreeMap(outcomes) }
        Files.createDirectories(path.toAbsolutePath().parent)
        val partial = path.resolveSibling("${path.fileName}.partial")
        Files.writeString(partial, ResultsFormat.encode(snapshot))
        Files.move(partial, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    internal fun outcome(verdict: Pair<Boolean, String>): String {
        val (ok, detail) = verdict
        return when {
            !ok -> "FAIL: $detail"
            passDetail -> "PASS ($detail)"
            else -> "PASS"
        }
    }

    internal fun causes(failure: Throwable): String {
        val chain = generateSequence(failure) { it.cause }
        val described = chain.joinToString(" <- ", transform = ::describe)
        return if (trace) "$described at ${chain.last().stackTrace.take(6).joinToString(" | ")}" else described
    }

    internal companion object {
        fun describe(failure: Throwable): String = "${failure::class.simpleName}: ${failure.message}"
    }
}

/**
 * The results file's format: one `key=value` line per scenario, sorted, escaped as `java.util.Properties`
 * reads it, and ASCII only, so a detail with a newline, a backslash, an `=` or any script reads back unchanged.
 */
object ResultsFormat {
    fun encode(results: Map<String, String>): String = buildString {
        results.toSortedMap().forEach { (key, value) ->
            escape(key, isKey = true)
            append('=')
            escape(value, isKey = false)
            append('\n')
        }
    }

    private fun StringBuilder.escape(text: String, isKey: Boolean) {
        text.forEachIndexed { index, char ->
            when {
                char == ' ' && (isKey || index == 0) -> append("\\ ")
                char == '\\' -> append("\\\\")
                char == '\t' -> append("\\t")
                char == '\n' -> append("\\n")
                char == '\r' -> append("\\r")
                char == '\u000c' -> append("\\f")
                char in "=:#!" -> append('\\').append(char)
                char < ' ' || char > '~' -> append("\\u%04x".format(char.code))
                else -> append(char)
            }
        }
    }
}
