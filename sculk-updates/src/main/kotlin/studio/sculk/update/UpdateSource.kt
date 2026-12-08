package studio.sculk.update

import studio.sculk.annotation.SculkExperimental
import java.net.URLEncoder

/** Where a plugin's releases are published. Each reads one public, unauthenticated endpoint. */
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
}

private fun encode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8).replace("+", "%20")
