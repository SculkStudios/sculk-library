package studio.sculk.presentation

import org.bukkit.entity.Player
import studio.sculk.annotation.SculkExperimental

/**
 * Lines a module adds to the sidebar of every HUD of one `Huds`: templates rendered like the layout's own lines,
 * with the same placeholders and animations. [showWhen], if set, is checked on the player's thread at least once
 * a second and leaves the section out while it is false. A HUD whose layout has no sidebar shows no section.
 *
 * Sections stack by [priority], highest on top. The layout's own lines are a section of priority 0 declared
 * before every other, so a section of positive priority shows above them and one of zero or less below. When
 * more than `Surface.Sidebar.MAX_LINES` lines stack up, the lowest-ranked lines are left out.
 */
@SculkExperimental
public class SidebarSection(
    public val id: String,
    lines: List<String>,
    public val priority: Int = 0,
    internal val showWhen: ((Player) -> Boolean)? = null,
) {
    public val lines: List<String> = lines.toList()

    init {
        require(id.isNotBlank()) { "a sidebar section needs an id" }
        require(this.lines.isNotEmpty()) { "the sidebar section '$id' has no lines" }
    }

    override fun toString(): String = "SidebarSection($id, priority=$priority, ${lines.size} lines)"

    internal companion object {
        /**
         * The lines a sidebar shows, with their numbers: [own] as a section of priority 0 ahead of [sections] of the same priority,
         * then the rest by priority, highest first, cut to the sidebar's line limit.
         */
        fun stack(own: List<SidebarLine>, sections: List<SidebarSection>): List<SidebarLine> {
            if (sections.isEmpty()) return own
            val ranked = (listOf(0 to own) + sections.map { section -> section.priority to section.lines.map { SidebarLine(it) } })
                .withIndex()
                .sortedWith(compareBy({ -it.value.first }, { it.index }))
            return ranked.flatMap { it.value.second }.take(Surface.Sidebar.MAX_LINES)
        }
    }
}
