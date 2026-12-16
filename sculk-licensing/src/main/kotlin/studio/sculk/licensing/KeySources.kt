package studio.sculk.licensing

import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.config.InvalidConfig
import studio.sculk.config.SculkConfig
import java.nio.file.Files
import java.nio.file.Path

/** The origin shown in diagnostics. It never includes a file's contents or a setting's value. */
@SculkExperimental
public enum class LicenseSource(internal val label: String) {
    EMBEDDED("the key in this download"),
    PROPERTY("a system property"),
    ENVIRONMENT("an environment variable"),
    FILE("a key file"),
    YAML("the plugin configuration"),
}

/** A read-only source or ordered chain. Resolution happens on the async dispatcher during startup. */
@SculkExperimental
public class KeySource internal constructor(internal val readers: List<KeyReader>)

internal class BuildMarkers(val user: String?, val nonces: List<String?>)

internal class KeyReader(
    val origin: LicenseSource,
    val markers: BuildMarkers? = null,
    val fallbackTexts: Set<String> = emptySet(),
    val config: Path? = null,
    val read: () -> String?,
)

internal class ResolvedKey(val key: KeyParse.Parsed, val origin: LicenseSource, val alsoHeldBy: Set<LicenseSource>)

internal class ResolvedKeys(val primary: ResolvedKey, val replacement: ResolvedKey?, val markers: BuildMarkers?)

private class FlatLicense : Exception()

private class BadYaml(val file: String, val line: Int?) : Exception()

private val placeholder = Regex("%%__[A-Za-z0-9_]+__%%")

private fun filled(value: String?): String? = value?.trim()?.takeUnless { it.isEmpty() || placeholder.matches(it) }

/** Sources are tried in the order supplied. Only the first usable key is sent on the initial request. */
@SculkExperimental
public object KeySources {
    /**
     * Reads constants set when the plugin was downloaded. Supply the exact fallback texts used by the download service.
     * The optional buyer id and up to four download nonces are sent to the service with licence checks.
     */
    public fun embedded(
        key: String,
        buyerId: String? = null,
        nonces: List<String> = emptyList(),
        fallbackTexts: Set<String> = emptySet(),
    ): KeySource {
        val markers = BuildMarkers(filled(buyerId), nonces.take(4).map(::filled))
        return KeySource(listOf(KeyReader(LicenseSource.EMBEDDED, markers, fallbackTexts.toSet()) { key }))
    }

    /** Reads a JVM property without changing it. */
    public fun systemProperty(name: String): KeySource = source(LicenseSource.PROPERTY) { System.getProperty(name) }

    /** Reads an environment variable. */
    public fun environment(name: String): KeySource = source(LicenseSource.ENVIRONMENT) { System.getenv(name) }

    /** Reads one UTF-8 key, with optional surrounding whitespace. */
    public fun file(path: Path): KeySource = source(LicenseSource.FILE) {
        if (Files.notExists(path)) return@source null
        val bytes = Files.newInputStream(path).use { it.readNBytes(4097) }
        require(bytes.size <= 4096)
        bytes.decodeToString(throwOnInvalidSequence = true)
    }

    /** Reads a dotted path without loading, migrating or saving the plugin's typed configuration. */
    public fun yaml(path: Path, field: String = "license.key"): KeySource =
        source(LicenseSource.YAML, path.takeIf { field == "license.key" }) {
            if (Files.notExists(path)) return@source null
            val values = when (val result = SculkConfig.read(path)) {
                is SculkResult.Success -> result.value
                is InvalidConfig -> throw BadYaml(path.fileName.toString(), result.line)
                else -> throw BadYaml(path.fileName.toString(), null)
            }
            var value: Any? = values
            for (part in field.split('.')) {
                if (value == null) return@source null
                if (field == "license.key" && part == "key" && value is String) throw FlatLicense()
                require(value is Map<*, *>)
                value = value[part]
            }
            if (value == null) return@source null
            require(value is String)
            environmentReference.replace(value) { match -> requireNotNull(System.getenv(match.groupValues[1])) }
        }

    /** Combines sources, remembering later copies and a possible configured replacement for an embedded key. */
    public fun firstOf(vararg sources: KeySource): KeySource = KeySource(sources.flatMap { it.readers })

    private val environmentReference = Regex("""\$\{([A-Za-z_][A-Za-z0-9_]*)}""")

    private fun source(origin: LicenseSource, config: Path? = null, read: () -> String?): KeySource =
        KeySource(listOf(KeyReader(origin, config = config, read = read)))
}

internal fun KeySource.resolve(): SculkResult<ResolvedKeys> {
    val found = mutableListOf<Pair<LicenseSource, KeyParse.Parsed>>()
    var failure: LicenseFailure? = null
    for (reader in readers) {
        val raw = try {
            reader.read()?.trimStart { it == ' ' || it in '\t'..'\r' }?.removePrefix("\uFEFF")
        } catch (_: FlatLicense) {
            failure = LicenseFailure(LicenseCode.LK_04, sentence = "Put license and key on two lines.", showYaml = true)
            continue
        } catch (bad: BadYaml) {
            val line = bad.line?.let { " at line $it" }.orEmpty()
            failure = LicenseFailure(LicenseCode.LK_04, "Check ${bad.file}$line.")
            continue
        } catch (_: Exception) {
            failure = LicenseFailure(LicenseCode.LK_04, "Check access to ${reader.origin.label}.")
            continue
        }
        val embedded = reader.origin == LicenseSource.EMBEDDED
        when {
            embedded && raw != null && raw.trim() in reader.fallbackTexts -> failure = failure ?: LicenseFailure(LicenseCode.LK_01)

            embedded && filled(raw) == null -> failure = failure ?: LicenseFailure(LicenseCode.LK_02)

            raw == null || raw.all { it == ' ' || it in '\t'..'\r' } -> continue

            raw.trim().equals("YOUR-KEY", ignoreCase = true) -> failure = LicenseFailure(
                LicenseCode.LK_04,
                sentence = "Replace YOUR-KEY with your licence key, then restart the server.",
            )

            else -> when (val parsed = KeyFormat.parse(raw)) {
                is KeyParse.Parsed -> found += reader.origin to parsed
                is KeyParse.Rejected -> failure = LicenseFailure(LicenseCode.LK_04)
            }
        }
    }
    val first = found.firstOrNull() ?: return failure ?: LicenseFailure(LicenseCode.LK_03)
    fun resolved(entry: Pair<LicenseSource, KeyParse.Parsed>): ResolvedKey {
        val others = found.filter { it.second.normalised == entry.second.normalised }.map { it.first }.toSet() - entry.first
        return ResolvedKey(entry.second, entry.first, java.util.Set.copyOf(others))
    }
    val replacement = if (first.first == LicenseSource.EMBEDDED) {
        found.firstOrNull { it.first != LicenseSource.EMBEDDED && it.second.normalised != first.second.normalised }
    } else {
        null
    }
    return SculkResult.success(ResolvedKeys(resolved(first), replacement?.let(::resolved), readers.firstNotNullOfOrNull { it.markers }))
}
