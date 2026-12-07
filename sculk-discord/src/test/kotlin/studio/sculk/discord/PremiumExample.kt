package studio.sculk.discord

import java.time.Instant

/** The status post the guide shows: icon, colour by meaning, one-line summary, sections, captioned media, link buttons, footer. */
internal fun premiumStatus(server: String, players: Int, version: String, at: Instant): ComponentsMessage = componentsMessage {
    container(accentColor = 0x57F287) {
        section(Thumbnail(MediaItem("https://cdn.example.com/icons/server.png"), description = "Server icon")) {
            text("## <server> is online", "server" to server)
            text("All systems normal · <players> players on <version>", "players" to players, "version" to version)
        }
        separator()
        text("### What changed\n- Spawn rebuilt for 26.3\n- Crates rebalanced")
        gallery(GalleryItem(MediaItem("https://cdn.example.com/shots/spawn.png"), "The new spawn at dusk"))
        separator()
        row {
            link("Open the store", "https://store.example.com")
            link("Read the changelog", "https://docs.example.com/changelog")
        }
        separator(divider = false)
        text("-# Sculk Studios · <time>", "time" to DiscordMarkdown.timestamp(at))
    }
}

internal val EXAMPLE_TIME: Instant = Instant.ofEpochSecond(1_796_000_000)
