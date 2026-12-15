package studio.sculk.command

import studio.sculk.annotation.SculkExperimental
import studio.sculk.docs.DocsHistory
import studio.sculk.docs.DocsManifest
import studio.sculk.permission.PermissionCheck

/**
 * Documents every form of [commands], whoever may use it, as [CommandManifest] lists them: usage,
 * description, whether the console may run it, and the permission that decides it, the innermost one
 * on its path. [history] gives `since`, `deprecated` and `removed` by usage prefix, such as
 * `/votes admin`: a form takes the history of the longest prefix its usage starts with.
 */
@SculkExperimental
public fun DocsManifest.Builder.commands(commands: Collection<CommandSpec>, history: Map<String, DocsHistory> = emptyMap()) {
    commands(
        commands.flatMap { spec ->
            spec.walk { true }.map { (path, entry) ->
                val decides = path.lastOrNull { it.requirement.check != null }?.requirement?.check
                DocsManifest.CommandForm(
                    spec.name,
                    spec.aliases,
                    entry.usage,
                    decides?.let(PermissionCheck::node),
                    SenderKind.CONSOLE in entry.accepts,
                    entry.description,
                    history.entries.filter { (prefix, _) -> entry.usage.startsWith(prefix) }.maxByOrNull { it.key.length }?.value
                        ?: DocsHistory.NONE,
                )
            }
        },
    )
}
