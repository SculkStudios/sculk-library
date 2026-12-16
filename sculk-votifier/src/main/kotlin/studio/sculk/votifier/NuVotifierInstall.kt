package studio.sculk.votifier

import org.snakeyaml.engine.v2.api.Load
import org.snakeyaml.engine.v2.api.LoadSettings
import org.snakeyaml.engine.v2.exceptions.MarkedYamlEngineException
import org.snakeyaml.engine.v2.exceptions.YamlEngineException
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.Secret
import studio.sculk.annotation.SculkExperimental
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import kotlin.io.path.readText

/**
 * What an installed NuVotifier holds, read from its data folder (`plugins/Votifier` on Paper and
 * BungeeCord): the [host] and [port] it listens on, its v2 [tokens], and its v1 [keys] from `rsa/`.
 * A plugin taking over from NuVotifier applies them with [toReceiverSettings], so the lists that hold
 * NuVotifier's key and tokens keep working. Only the file layout is read; no NuVotifier code runs.
 *
 * A part that is missing is null or empty; one that is present but unreadable is too, and [problems]
 * says which, never quoting a key or a token. Immutable; [toString] shows no secret.
 */
@SculkExperimental
public class NuVotifierInstall internal constructor(
    /** The address NuVotifier binds, or null when its config names none. */
    public val host: String?,
    /** The port NuVotifier listens on, or null when its config has no port from 1 to 65535. */
    public val port: Int?,
    tokens: Map<String, Secret>,
    /** NuVotifier's v1 key pair, or null when `rsa/` holds no readable RSA-2048 pair. */
    public val keys: VotifierKeys?,
    /** False when NuVotifier's config switches protocol v1 off. */
    public val acceptsV1: Boolean,
    problems: List<String>,
) {
    /** The v2 token of each service name, `default` among them when NuVotifier has one. */
    public val tokens: Map<String, Secret> = tokens.toMap()

    /** One sentence per part that was present but could not be read. Never a secret. */
    public val problems: List<String> = problems.toList()

    /**
     * Whether [keys] is NuVotifier's pair, compared as keys rather than as text, so a list holding
     * NuVotifier's public key reads votes for a receiver using [keys]. False when NuVotifier has no pair.
     */
    public fun hasSameKeys(keys: VotifierKeys?): Boolean = this.keys != null && this.keys == keys

    /**
     * [base] with NuVotifier's host, port and key in place of its own where NuVotifier has them, and
     * NuVotifier's token for every service it names, replacing [base]'s token of that name in any case.
     * Tokens only [base] has are kept. Protocol v1 stays off when NuVotifier switched it off, since a
     * receiver taking over must not reopen what its owner closed; throws [IllegalArgumentException] when
     * that leaves neither protocol, because [base] accepts only v1. Two receivers cannot share a port:
     * remove NuVotifier, or leave it receiving, before opening a receiver with the result.
     */
    public fun toReceiverSettings(base: VoteReceiverSettings = VoteReceiverSettings()): VoteReceiverSettings {
        val theirs = tokens.keys.map { it.lowercase(Locale.ROOT) }.toSet()
        val kept = base.tokens.filterKeys { it.lowercase(Locale.ROOT) !in theirs }
        return VoteReceiverSettings(
            port = port ?: base.port,
            host = host ?: base.host,
            keys = keys ?: base.keys,
            tokens = kept + tokens,
            acceptV1 = base.acceptV1 && acceptsV1,
            acceptV2 = base.acceptV2,
            limits = base.limits,
            proxies = base.proxies,
        )
    }

    override fun toString(): String = "NuVotifierInstall(${host ?: "?"}:${port ?: "?"}, keys=${keys?.fingerprint ?: "none"}, " +
        "services=${tokens.keys.sorted()}, problems=${problems.size})"

    @SculkExperimental
    public companion object {
        /** The file NuVotifier keeps its settings in, inside its data folder. */
        public const val CONFIG_FILE: String = "config.yml"

        /** The folder NuVotifier keeps its v1 key pair in, inside its data folder. */
        public const val KEY_DIRECTORY: String = "rsa"

        private const val MAX_PORT = 65_535
        private const val MAX_CONFIG_CODE_POINTS = 1_000_000

        // NuVotifier's file is trusted no more than any YAML an owner pastes: no aliases, bounded size.
        private val LOAD = LoadSettings.builder()
            .setAllowDuplicateKeys(false)
            .setMaxAliasesForCollections(0)
            .setCodePointLimit(MAX_CONFIG_CODE_POINTS)
            .build()

        /**
         * Reads NuVotifier's data folder [directory]. A success holding null when there is no
         * [CONFIG_FILE] in it; a failure when the file cannot be read or is not YAML. Reads files:
         * call it off the main thread.
         */
        public fun read(directory: Path): SculkResult<NuVotifierInstall?> {
            val file = directory.resolve(CONFIG_FILE)
            if (!Files.isRegularFile(file)) return SculkResult.success(null)
            val tree = try {
                Load(LOAD).loadFromString(file.readText())
            } catch (syntax: MarkedYamlEngineException) {
                // The exception's message quotes the offending line, which may hold a token; only the problem is kept.
                val line = syntax.problemMark.map { " line ${it.line + 1}" }.orElse("")
                return SculkFailure.InvalidInput(
                    "NuVotifier's $file$line",
                    "valid YAML",
                    syntax.problem ?: "a syntax error",
                    "Check indentation and quoting around that line.",
                )
            } catch (syntax: YamlEngineException) {
                return SculkFailure.InvalidInput("NuVotifier's $file", "valid YAML", syntax.message ?: "a syntax error")
            } catch (unreadable: IOException) {
                return SculkFailure.OperationFailed("read NuVotifier's $file", unreadable)
            }
            val root = tree as? Map<*, *> ?: emptyMap<Any, Any>()
            val problems = mutableListOf<String>()
            val rawPort = root["port"]
            val port = ((rawPort as? Number)?.toInt() ?: rawPort?.toString()?.trim()?.toIntOrNull())?.takeIf { it in 1..MAX_PORT }
            if (rawPort != null && port == null) problems += "$CONFIG_FILE port is not a port from 1 to $MAX_PORT"
            val host = (root["host"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
            val tokens = when (val section = root["tokens"]) {
                null -> emptyMap()

                is Map<*, *> ->
                    section.entries
                        .mapNotNull { (name, token) ->
                            if (name == null || token == null) null else name.toString() to token.toString().trim()
                        }
                        .filter { (_, token) -> token.isNotEmpty() }
                        .associate { (name, token) -> name to Secret(token) }

                else -> {
                    problems += "$CONFIG_FILE tokens is not a section of service names"
                    emptyMap()
                }
            }
            val acceptsV1 = root["disable-v1-protocol"] != true
            val keys = readKeys(directory.resolve(KEY_DIRECTORY), problems)
            return SculkResult.success(NuVotifierInstall(host, port, tokens, keys, acceptsV1, problems))
        }

        private fun readKeys(folder: Path, problems: MutableList<String>): VotifierKeys? {
            val publicThere = Files.isRegularFile(folder.resolve(VotifierKeys.PUBLIC_KEY_FILE))
            val privateThere = Files.isRegularFile(folder.resolve(VotifierKeys.PRIVATE_KEY_FILE))
            if (!publicThere && !privateThere) return null
            if (!publicThere || !privateThere) {
                problems += "$KEY_DIRECTORY holds only one of ${VotifierKeys.PUBLIC_KEY_FILE} and ${VotifierKeys.PRIVATE_KEY_FILE}"
                return null
            }
            return when (val loaded = VotifierKeys.load(folder)) {
                is SculkResult.Success -> loaded.value

                is SculkFailure -> {
                    problems += "$KEY_DIRECTORY does not hold a readable RSA-${VotifierKeys.KEY_BITS} key pair"
                    null
                }
            }
        }
    }
}
