package studio.sculk.tooling.init

import studio.sculk.annotation.SculkInternal

/**
 * The instructions a project gives coding assistants: `AGENTS.md`, whose Sculk block sits between [BEGIN] and
 * [END] and belongs to Sculk, while everything outside it belongs to the project; `CLAUDE.md`, which imports it;
 * and a Cursor rule that points at it.
 */
@SculkInternal
public object AgentFiles {
    /** The line that opens the block Sculk owns. */
    public const val BEGIN: String = "<!-- BEGIN:sculk-agent-rules -->"

    /** The line that closes it. */
    public const val END: String = "<!-- END:sculk-agent-rules -->"

    /** Where the Cursor rule lives, relative to the project directory. */
    public const val CURSOR_RULE: String = ".cursor/rules/sculk.mdc"

    /** The Sculk block for a project built against [sculkVersion], markers included, without a final newline. */
    public fun rules(sculkVersion: String): String =
        Templates.render(Templates.load("agent-rules.md.tmpl"), mapOf("sculkVersion" to sculkVersion), emptyMap()).trimEnd()

    /** `CLAUDE.md` for a new project: an import of `AGENTS.md`, so both assistants read one file. */
    public fun claude(): String = Templates.load("CLAUDE.md.tmpl").trimEnd() + "\n"

    /** What [CURSOR_RULE] holds in a new project, ending in a newline. */
    public fun cursorRule(): String = Templates.load("sculk.mdc.tmpl").trimEnd() + "\n"

    /**
     * [existing] `AGENTS.md` with its Sculk block replaced by the one for [sculkVersion]. Text outside the
     * markers is kept as it is; a file without the block gets it appended, and no file gets one holding only
     * the block. A file with a marker but not the pair is left alone, since rewriting it could lose the
     * project's own text: the result is null.
     */
    public fun refresh(existing: String?, sculkVersion: String): String? {
        val block = rules(sculkVersion)
        if (existing == null) return "# Agent instructions\n\n$block\n"
        val text = existing.replace("\r\n", "\n")
        val begin = text.indexOf(BEGIN)
        val end = text.indexOf(END)
        return when {
            begin < 0 && end < 0 -> text.trimEnd() + "\n\n" + block + "\n"
            begin < 0 || end < begin -> null
            else -> text.substring(0, begin) + block + text.substring(end + END.length)
        }
    }
}
