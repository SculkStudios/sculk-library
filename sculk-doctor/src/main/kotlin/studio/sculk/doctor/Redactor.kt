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
 *    such a key is left out whole, with the comments inside it, so a multi-line key leaves nothing behind, however it
 *    is quoted or indented. A `{ … }` or `[ … ]` is masked whole when a key inside it names a secret. So is a setting or
 *    a section under such a key that is switched off with `#`. Other comments and the key order stay as written.
 * 2. **By value**, for any text ([text]): what [patterns] match, by default [FailureSettings.DEFAULT_REDACTIONS]
 *    (private keys in PEM form, webhook URLs, a user and password in a URL, bearer tokens, `token=`-style pairs,
 *    which keep their key), and every secret the plugin holds that was passed to [withSecrets].
 *
 * Immutable and thread-safe; each `with` function returns a new redactor. A redactor masks what it recognises and
 * nothing more, so a plugin with secrets under unusual names adds them with [withSecretKeys] or [withSecretPaths].
 */
@SculkExperimental
public class Redactor private constructor(
    /** What is masked wherever it appears. A match with a third group keeps its first two, so `token=` keeps its key. */
    public val patterns: List<Regex>,
    /** Words that make a YAML key a secret when its name contains one, compared without case, `-`, `_` and spaces. */
    public val secretKeys: List<String>,
    private val secretPaths: Set<String>,
    private val known: List<Secret>,
) {
    private val credentials = CredentialMask(known, MIN_SECRET_LENGTH)
    private val keys = SecretKeys(secretKeys, secretPaths)

    /** Masks known secrets and their URL-encoded forms, longest first, then what [patterns] match. */
    public fun text(text: String): String = credentials.mask(text, patterns)

    /**
     * Masks a YAML document by key and then by value. Text that is not valid YAML is masked line by line, and then more
     * than the secret itself can be left out.
     */
    public fun yaml(text: String): String = text(byKey(text))

    /**
     * [yaml] for a file [name]d `.yml` or `.yaml`, also as a backup such as `config.yml.v1.bak` or `config.yml~`. In
     * `.properties` and `.env` files, `.env.production` included, the whole value of a key that names a secret is masked,
     * over as many lines as it has. [text] for any other.
     */
    public fun file(name: String, text: String): String = when {
        YAML_NAME.containsMatchIn(name) -> yaml(text)
        PROPERTIES_NAME.containsMatchIn(name) -> text(properties(withoutPrivateKeys(text)))
        else -> text(text)
    }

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
     * `hooks[2].url`, `servers."play.example.org".dsn`); a list index matches every entry of the list, and a `*` every
     * entry of a map or a list, so `sites.*.key` masks the key of each site an owner names; a key that is a `*` itself is
     * written `"*"`. A setting switched off with `#` is masked by its key alone, not by its path.
     *
     * For a Sculk configuration file, pass the paths of its secret fields:
     * `config.fields().filter { it.secret }.map { it.path }`. They are those of the settings as loaded, so an entry added
     * to the file since then is masked only when its key names a secret.
     */
    public fun withSecretPaths(paths: Collection<String>): Redactor {
        require(paths.none { it.isBlank() }) { "A secret path cannot be blank." }
        return Redactor(patterns, secretKeys, secretPaths + paths.map(SecretKeys::path), known)
    }

    /** Also masks what each of [extra] matches, wherever it appears. */
    public fun withPatterns(extra: Collection<Regex>): Redactor = Redactor(patterns + extra, secretKeys, secretPaths, known)

    private fun byKey(text: String): String {
        val bare = text.removePrefix(BYTE_ORDER_MARK)
        val values = YamlValues(keys, credentials)
        val masked = values.mask(bare) ?: run {
            // A key in PEM form pasted without quotes or indentation is what keeps many a file from being read.
            val rest = withoutPrivateKeys(bare)
            values.mask(rest) ?: YamlLines(keys).mask(rest)
        }
        return text.substring(0, text.length - bare.length) + switchedOff(withoutPrivateKeys(masked))
    }

    // Before any mask by key, which would take the first line of a key and leave the rest without its beginning.
    private fun withoutPrivateKeys(text: String) = CredentialMask.PRIVATE_KEY.replace(text, Secret.REDACTED)

    private fun properties(text: String): String = maskEach(text, PROPERTY) { match ->
        if (!names(match.groupValues[2].trim())) return@maskEach null
        val value = PROPERTY_VALUE.matchAt(text, match.range.last + 1) ?: return@maskEach null
        match.value + Secret.REDACTED to value.range.last + 1
    }

    /** Masks the settings in comments, with the commented lines that belong to them. */
    private fun switchedOff(text: String): String = maskEach(text, SWITCHED_OFF) { match ->
        val (start, key, value) = match.destructured
        if (!names(YamlLines.unquote(key))) return@maskEach null
        val end = match.range.last + 1
        val opens = value.isEmpty() || BLOCK.matches(value)
        val stop = if (opens) commented(text, end, start.length) else end
        // `#password: a b` was a setting; `# password: what it is for` is a sentence.
        val setting = if (opens) stop > end else start.endsWith('#') || WORD.matches(value)
        if (setting) "$start$key: ${Secret.REDACTED}" to stop else null
    }

    /** Where the commented lines after [end] stop that are indented deeper than [column], or are entries of a list at it. */
    private fun commented(text: String, end: Int, column: Int): Int {
        var stop = end
        var line = COMMENTED.matchAt(text, end)
        while (line != null) {
            val (before, content) = line.destructured
            val next = line.range.last + 1
            // A `#` alone between two of them belongs to neither.
            if (content.isNotEmpty()) {
                if (before.length < column || (before.length == column && !content.startsWith("- "))) return stop
                stop = next
            }
            line = COMMENTED.matchAt(text, next)
        }
        return stop
    }

    private fun names(key: String) = keys.matches(KeyPath(key, null))

    /**
     * Replaces each match of [key] for which [secret] gives a text and where the secret ends. After any other the search goes
     * on behind the key alone, so a value that looks open cannot cover the secret below it.
     */
    private inline fun maskEach(text: String, key: Regex, secret: (MatchResult) -> Pair<String, Int>?): String {
        val out = StringBuilder()
        var from = 0
        var match = key.find(text)
        while (match != null) {
            val found = secret(match)
            if (found != null) {
                out.append(text, from, match.range.first).append(found.first)
                from = found.second
            }
            val next = maxOf(from, match.range.last + 1)
            match = if (next < text.length) key.find(text, next) else null
        }
        return if (from == 0) text else out.append(text, from, text.length).toString()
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
            "licencekey",
            "passphrase",
            "pwd",
            "access-key",
            "signing-key",
            "encryption-key",
            "auth-key",
            "master-key",
            "passcode",
            "dbpass",
            "databasepass",
            "sqlpass",
            "redispass",
            "mongopass",
            "smtppass",
            "pgpass",
            "mailpass",
            "userpass",
            "rconpass",
            "ftppass",
        )

        /** Masks [FailureSettings.DEFAULT_REDACTIONS] by value and [DEFAULT_SECRET_KEYS] by key. */
        public val default: Redactor = Redactor(FailureSettings.DEFAULT_REDACTIONS, DEFAULT_SECRET_KEYS, emptySet(), emptyList())

        private const val BYTE_ORDER_MARK = "\uFEFF"
        private val YAML_NAME = Regex("""\.ya?ml(?![a-z])""", RegexOption.IGNORE_CASE)
        private val PROPERTIES_NAME = Regex("""(?:\.properties|\.env)(?![a-z])""", RegexOption.IGNORE_CASE)
        private val PROPERTY = Regex("""(?m)^(\h*+(?:[#!]++\h*+)?([^\s#!=:][^\r\n=:]*+)[=:]\h*+)""")

        /** A quoted text over any number of lines and what follows it, or lines that each end in a `\`. */
        private val PROPERTY_VALUE = Regex(
            """(?:"(?:\\[\s\S]|[^"\\])*+"|'[^']*+')[^\r\n]*+|(?:\\(?:\r\n|[\r\n])|[^\r\n])++""",
        )
        private val SWITCHED_OFF = Regex("""(?m)^(\h*+#++(?:\h*+-\h++|\h++)?)([^\s:#-][^:#\r\n]*+):(?:\h++([^\r\n]*+))?$""")
        private val COMMENTED = Regex("""(?:\r\n|[\r\n])(\h*+#++\h*+)([^\r\n]*+)""")
        private val BLOCK = Regex("""[|>][+\-\d]*+\h*+""")
        private val WORD = Regex("""(?:"[^"]*+"|'[^']*+'|\S++)\h*+(?:(?<=\h)#.*+)?""")
    }
}
