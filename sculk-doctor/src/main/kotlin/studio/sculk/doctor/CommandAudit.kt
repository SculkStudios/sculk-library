package studio.sculk.doctor

import studio.sculk.command.CommandNode
import studio.sculk.command.CommandSpec
import studio.sculk.command.Confirmation
import studio.sculk.diagnostics.Finding
import studio.sculk.diagnostics.FindingAudience
import studio.sculk.diagnostics.Severity

/** The SD110 audit of one command tree; see [RuntimeChecks.commandTree]. */
internal object CommandAudit {
    private val DESTRUCTIVE = setOf("reset", "delete", "wipe", "clear", "purge", "remove", "drop", "erase")
    private val ADMINISTRATIVE = setOf("reload", "debug", "migrate", "import", "export")

    fun findings(spec: CommandSpec): List<Finding> = buildList {
        fun visit(node: CommandNode, path: List<CommandNode>) {
            val here = path + node
            val usage = "/" + here.joinToString(" ") { if (it is CommandNode.Literal) it.name else "<${it.name}>" }
            val guarded = here.any { it.requirement.checks.isNotEmpty() }
            if (node is CommandNode.Literal && path.isNotEmpty()) {
                val word = (node.aliases + node.name).firstOrNull { it in DESTRUCTIVE || it in ADMINISTRATIVE }
                if (word != null && !guarded) {
                    add(
                        Finding(
                            "SD110",
                            Severity.WARNING,
                            "$usage runs for anyone, but '$word' changes or reloads what every player relies on.",
                            "Set a permission on the '${node.name}' branch, such as permission = \"${spec.name}.admin\".",
                            subject = usage,
                            kind = "unguarded",
                            audience = FindingAudience.DEVELOPER,
                        ),
                    )
                }
                if (word in DESTRUCTIVE && !confirms(node)) {
                    add(
                        Finding(
                            "SD110",
                            Severity.INFO,
                            "$usage runs at once, without asking the sender to confirm.",
                            "Add confirm(10.seconds) to the '${node.name}' branch, so a slip of the keyboard cannot run it.",
                            subject = usage,
                            kind = "unconfirmed",
                            audience = FindingAudience.DEVELOPER,
                        ),
                    )
                }
            }
            if (node.executor == null && node.children.isEmpty()) {
                add(
                    Finding(
                        "SD110",
                        Severity.WARNING,
                        "$usage leads nowhere: it has nothing to run and nothing after it.",
                        "Give the branch an executes { } block, or remove it.",
                        subject = usage,
                        kind = "dead-end",
                        audience = FindingAudience.DEVELOPER,
                    ),
                )
            }
            node.children.forEach { visit(it, here) }
        }
        visit(spec.root, emptyList())
    }

    /** An executable `confirm` child confirms the bare branch, never a different path below it. */
    private fun confirms(node: CommandNode): Boolean {
        val confirmation = node.children.filterIsInstance<CommandNode.Literal>().firstOrNull { it.name == "confirm" && it.executor != null }
        val own = node.executor?.let { executor -> executor.middleware.any { it is Confirmation } } ?: true
        if (!own && confirmation == null) return false
        return node.children.all { child ->
            if (child === confirmation) child.children.all(::confirms) else confirms(child)
        }
    }
}
