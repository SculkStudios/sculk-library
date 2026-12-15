package docs.pages.guides_docs_manifest

import kotlinx.serialization.Serializable
import studio.sculk.command.command
import studio.sculk.config.Comment
import studio.sculk.config.ConfigHistory
import studio.sculk.docs.DocsHistory
import studio.sculk.docs.DocsManifest
import studio.sculk.permission.PermissionGroup

@Serializable
internal data class PartySettings(
    @Comment("Votes needed to start a party.")
    @ConfigHistory(since = "2.0.0")
    val requiredVotes: Int = 50,
)

@Serializable
internal data class VotesConfig(val voteParty: PartySettings = PartySettings())

internal object VotePermissions : PermissionGroup("votes") {
    val reload = permission("admin.reload", "Reload the configuration")
}

internal val votesCommand = command("votes", "v") {
    literal("reload") {
        description = "Reload the configuration."
        permission(VotePermissions.reload)
        executes { reply("<success>Reloaded.") }
    }
}
