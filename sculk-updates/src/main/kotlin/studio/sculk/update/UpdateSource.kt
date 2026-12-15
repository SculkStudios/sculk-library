package studio.sculk.update

import studio.sculk.annotation.SculkExperimental
import java.net.URI
import java.net.URLEncoder

/**
 * Where a plugin's releases are published. Each reads one public, unauthenticated endpoint: a service's API, or a
 * [Json] or [PlainText] document the plugin's author publishes.
 */
@SculkExperimental
public sealed interface UpdateSource {
    /** The service's name, for messages. */
    public val service: String

    /** Where a person downloads the release. */
    public val page: String

    /** The endpoint read. */
    public val endpoint: String

    /**
     * A Modrinth project: the newest version whose type is in [types] and, when [loaders] is not empty, that names
     * one of them (`paper`, `folia`, `velocity`).
     */
    @SculkExperimental
    public data class Modrinth(
        val project: String,
        val loaders: List<String> = emptyList(),
        val types: Set<String> = setOf("release"),
        val apiUrl: String = "https://api.modrinth.com/v2",
    ) : UpdateSource {
        init {
            require(project.isNotBlank()) { "A Modrinth project id or slug is required." }
        }

        override val service: String get() = "Modrinth"
        override val page: String get() = "https://modrinth.com/project/${encode(project)}/versions"
        override val endpoint: String get() = "${apiUrl.trimEnd('/')}/project/${encode(project)}/version"
    }

    /**
     * A Hangar project, `Owner/Slug` as in its page's address: its newest release, or the newest version in
     * [channel] when one is named.
     */
    @SculkExperimental
    public data class Hangar(val project: String, val channel: String? = null, val apiUrl: String = "https://hangar.papermc.io/api/v1") :
        UpdateSource {
        init {
            require(HANGAR.matches(project)) { "A Hangar project is Owner/Slug, found '$project'." }
        }

        override val service: String get() = "Hangar"
        override val page: String get() = "https://hangar.papermc.io/$project"
        override val endpoint: String
            get() = "${apiUrl.trimEnd('/')}/projects/${project.substringAfter('/')}/" +
                (channel?.let { "latest?channel=${encode(it)}" } ?: "latestrelease")

        private companion object {
            val HANGAR = Regex("^[A-Za-z0-9][A-Za-z0-9_.-]*/[A-Za-z0-9][A-Za-z0-9_.-]*$")
        }
    }

    /** A GitHub repository, `owner/name`: its latest release, which GitHub defines as the newest that is neither draft nor pre-release. */
    @SculkExperimental
    public data class GitHub(val repository: String, val apiUrl: String = "https://api.github.com") : UpdateSource {
        init {
            require(REPOSITORY.matches(repository)) { "A GitHub repository is owner/name, found '$repository'." }
        }

        override val service: String get() = "GitHub"
        override val page: String get() = "https://github.com/$repository/releases/latest"
        override val endpoint: String get() = "${apiUrl.trimEnd('/')}/repos/$repository/releases/latest"

        private companion object {
            val REPOSITORY = Regex("^[A-Za-z0-9][A-Za-z0-9_.-]*/[A-Za-z0-9][A-Za-z0-9_.-]*$")
        }
    }

    /**
     * A JSON document the plugin's author publishes at [url], for a store with no public API (BuiltByBit,
     * Polymart) or an own site: the version is the text at [versionField], and the download page the text at
     * [pageField] when the document has one there, otherwise [page]. Fields are dotted paths, and a number
     * steps into a list: `releases.0.version` reads `{"releases": [{"version": "2.1.0"}]}`. A version written
     * as a JSON number is read as its text. Each path in [extraFields], such as `minimumSupported` or `notice`, is
     * read the same way into [UpdateStatus.fields] when the document holds text there.
     */
    @SculkExperimental
    public data class Json(
        val url: String,
        val versionField: String = "version",
        val pageField: String? = "url",
        override val page: String = url,
        override val service: String = hostOf(url),
        val extraFields: List<String> = emptyList(),
    ) : UpdateSource {
        init {
            requireHttp(url)
            require(versionField.isNotBlank() && pageField?.isBlank() != true && extraFields.none { it.isBlank() }) {
                "A JSON field is a dotted path such as 'latest.version'."
            }
        }

        override val endpoint: String get() = url
    }

    /**
     * A plain-text document at [url] whose whole body, trimmed, is the newest version, such as `2.1.0`; a
     * person downloads it from [page].
     */
    @SculkExperimental
    public data class PlainText(val url: String, override val page: String = url, override val service: String = hostOf(url)) :
        UpdateSource {
        init {
            requireHttp(url)
        }

        override val endpoint: String get() = url
    }
}

private fun requireHttp(url: String) {
    val uri = runCatching { URI(url) }.getOrNull()
    require(uri != null && uri.scheme in setOf("http", "https") && !uri.host.isNullOrEmpty()) {
        "An update source URL is an http or https address, found '$url'."
    }
}

private fun hostOf(url: String): String = runCatching { URI(url).host }.getOrNull() ?: url

private fun encode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8).replace("+", "%20")
