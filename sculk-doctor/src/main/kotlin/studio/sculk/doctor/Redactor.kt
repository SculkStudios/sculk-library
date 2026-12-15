package studio.sculk.doctor

import studio.sculk.Secret
import studio.sculk.annotation.SculkExperimental
import studio.sculk.diagnostics.Finding
import studio.sculk.failure.CredentialMask
import studio.sculk.failure.FailureSettings

/**
 * Masks credentials in text that leaves the server: `doctor.json`, a [Doctor.supportBundle] and anything a plugin
 * sends with them. Every mask reads [Secret.REDACTED]. Two passes:
 *
 * 1. **By key**, for YAML ([yaml]): a value whose key names a secret ([secretKeys], such as `password`, `token`
 *    or `webhook`) or sits at one of [withSecretPaths]' paths is masked, and a section, list or block scalar under
 *    such a key is left out whole, so a multi-line key leaves nothing behind. A `{ … }` or `[ … ]` written on one
 *    line is masked whole when a key inside it names a secret. Comments and key order stay as written.
 * 2. **By value**, for any text ([text]): what [patterns] match, by default [FailureSettings.DEFAULT_REDACTIONS]
 *    (webhook URLs, a user and password in a URL, bearer tokens, `token=`-style pairs, which keep their key), and
 *    every secret the plugin holds that was passed to [withSecrets].
 *
 * Immutable and thread-safe; each `with` function returns a new redactor. A redactor masks what it recognises and
 * nothing more, so a plugin with secrets under unusual names adds them with [withSecretKeys] or [withSecretPaths].
 */
@SculkExperimental
public class Redactor private constructor(
    /** What is masked wherever it appears. A match with a third group keeps its first two, so `token=` keeps its key. */
    public val patterns: List<Regex>,
    /** Words that make a YAML key a secret when its name contains one, compared without case. */
    public val secretKeys: List<String>,
    private val secretPaths: Set<String>,
    private val known: List<Secret>,
) {
    private val credentials = CredentialMask(known, MIN_SECRET_LENGTH)

    /** Masks known secrets and their URL-encoded forms, longest first, then what [patterns] match. */
    public fun text(text: String): String = credentials.mask(text, patterns)

    /** Masks a YAML document by key and then by value; lines that are not `key: value` pass through to the value pass. */
    public fun yaml(text: String): String = text(byKey(text))

    /** [yaml] for a file [name]d `.yml` or `.yaml`, [text] for any other. */
    public fun file(name: String, text: String): String =
        if (name.endsWith(".yml", ignoreCase = true) || name.endsWith(".yaml", ignoreCase = true)) yaml(text) else text(text)

    /** [finding] with its message, fix and subject masked by [text]. */
    public fun finding(finding: Finding): Finding =
        finding.copy(message = text(finding.message), fix = text(finding.fix), subject = finding.subject?.let(::text))

    /**
     * Also masks each of [secrets] wherever it appears, such as the database password the plugin read. A value shorter
     * than [MIN_SECRET_LENGTH] is ignored, since masking it would blank unrelated text.
     */
    public fun withSecrets(secrets: Collection<Secret>): Redactor =
        Redactor(patterns, secretKeys, secretPaths, (known + secrets).distinct())

    /** [withSecrets] for one value. */
    public fun withSecret(secret: Secret): Redactor = withSecrets(listOf(secret))

    /** Also treats a YAML key as a secret when its name contains one of [words]. */
    public fun withSecretKeys(words: Collection<String>): Redactor {
        require(words.none { it.isBlank() }) { "A secret key word cannot be blank." }
        return Redactor(patterns, (secretKeys + words.map { it.lowercase() }).distinct(), secretPaths, known)
    }

    /**
     * Also masks the YAML values at [paths], dotted from the top as a configuration file names them (`database.url`,
     * `hooks[2].url`); a list index matches every entry of the list. For a Sculk configuration file, pass the paths of
     * its secret fields: `config.fields().filter { it.secret }.map { it.path }`.
     */
    public fun withSecretPaths(paths: Collection<String>): Redactor {
        require(paths.none { it.isBlank() }) { "A secret path cannot be blank." }
        return Redactor(patterns, secretKeys, secretPaths + paths.map(::normalise), known)
    }

    /** Also masks what each of [extra] matches, wherever it appears. */
    public fun withPatterns(extra: Collection<Regex>): Redactor = Redactor(patterns + extra, secretKeys, secretPaths, known)

    private fun isSecret(path: List<String>): Boolean {
        if (normalise(path.joinToString(".")) in secretPaths) return true
        val key = path.last().lowercase()
        return secretKeys.any { it in key }
    }

    /** Where the flow collection on [line] starts when a key inside it names a secret, or -1. */
    private fun secretFlow(line: String, path: List<String>): Int {
        val start = line.indexOfFirst { it == '{' || it == '[' }
        if (start < 0) return -1
        val keys = FLOW_KEY.findAll(line, start).map { it.groupValues[1].trim().trim('"', '\'') }
        return if (keys.any { isSecret(path + it) }) start else -1
    }

    private fun byKey(text: String): String {
        val out = ArrayList<String>()
        val parents = ArrayList<Pair<Int, String>>()
        // Lines indented deeper than this belong to a section, list or block scalar under a secret key, and are left out.
        var dropDeeperThan = -1
        var dropList = false
        for (line in text.lines()) {
            val indent = line.indexOfFirst { !it.isWhitespace() }.let { if (it < 0) Int.MAX_VALUE else it }
            if (dropDeeperThan >= 0) {
                if (line.isBlank() || indent > dropDeeperThan) continue
                // YAML allows a sequence at the same indentation as its parent key.
                if (dropList && indent == dropDeeperThan && LIST_ITEM.containsMatchIn(line)) continue
                dropDeeperThan = -1
            }
            val match = if (line.trimStart().startsWith("#")) null else KEY_LINE.matchEntire(line)
            if (match == null) {
                val flow = if (line.trimStart().startsWith("#")) -1 else secretFlow(line, emptyList())
                out += if (flow < 0) line else line.substring(0, flow) + Secret.REDACTED
                if (flow >= 0) dropDeeperThan = indent
                continue
            }
            val keyIndent = match.groupValues[1].length
            while (parents.isNotEmpty() && parents.last().first >= keyIndent) parents.removeAt(parents.size - 1)
            val key = match.groupValues[2].trim().trim('"', '\'')
            val path = parents.map { it.second } + key
            val value = match.groupValues[3]
            val opens = value.isBlank() || value.startsWith("#")
            if (!isSecret(path)) {
                val flow = secretFlow(line, path)
                if (flow >= 0) {
                    out += line.substring(0, flow) + Secret.REDACTED
                    dropDeeperThan = keyIndent
                    continue
                }
                out += line
                if (opens) parents += keyIndent to key
                continue
            }
            out += line.substring(0, keyIndent) + match.groupValues[2] + ": " + Secret.REDACTED
            // Plain and quoted scalars can span lines too, with no block indicator.
            dropDeeperThan = keyIndent
            dropList = opens
        }
        // A dropped block at the end also drops the empty string after the last newline.
        if (text.endsWith("\n") && out.lastOrNull() != "") out += ""
        return out.joinToString("\n")
    }

    @SculkExperimental
    public companion object {
        /** Secrets shorter than this are not searched for by value. */
        public const val MIN_SECRET_LENGTH: Int = 6

        /** The words that make a YAML key a secret unless a plugin adds more. */
        public val DEFAULT_SECRET_KEYS: List<String> = listOf(
            "password",
            "passwd",
            "secret",
            "token",
            "webhook",
            "credential",
            "api-key",
            "apikey",
            "api_key",
            "private-key",
            "private_key",
            "privatekey",
            "license-key",
            "licence-key",
            "licensekey",
        )

        /** Masks [FailureSettings.DEFAULT_REDACTIONS] by value and [DEFAULT_SECRET_KEYS] by key. */
        public val default: Redactor = Redactor(FailureSettings.DEFAULT_REDACTIONS, DEFAULT_SECRET_KEYS, emptySet(), emptyList())

        private val KEY_LINE = Regex("""^(\h*+(?:-\h++)*+)("[^"]*+"|'[^']*+'|[^\s#'":][^:#]*+)\h*+:(?:\h++(.*))?$""")
        private val FLOW_KEY = Regex("""[{\[,]\h*+("[^"]*+"|'[^']*+'|[^\s#'":{}\[\],][^:{}\[\],]*+)\h*+:""")
        private val LIST_ITEM = Regex("""^\h*+-(?:\h|$)""")
        private val INDEX = Regex("""\[\d+]""")

        private fun normalise(path: String) = path.replace(INDEX, "").lowercase()
    }
}
