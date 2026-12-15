package studio.sculk.permission

import studio.sculk.annotation.SculkExperimental
import studio.sculk.docs.DocsHistory
import studio.sculk.docs.DocsManifest

/**
 * Documents [permissions] in the order given: node, default as `plugin.yml` writes it, description, and
 * the children a holder is granted. A child the permission denies is left out, as the manifest lists
 * only what a holder gains. [history] gives `since`, `deprecated` and `removed` by node.
 */
@SculkExperimental
public fun DocsManifest.Builder.permissions(permissions: Collection<Permission>, history: Map<String, DocsHistory> = emptyMap()) {
    permissions(
        permissions.map { permission ->
            DocsManifest.PermissionNode(
                permission.node,
                when (permission.default) {
                    PermissionDefault.EVERYONE -> "true"
                    PermissionDefault.OPERATORS -> "op"
                    PermissionDefault.NON_OPERATORS -> "not op"
                    PermissionDefault.NOBODY -> "false"
                },
                permission.description,
                permission.children.filterValues { it }.keys.toList(),
                history[permission.node] ?: DocsHistory.NONE,
            )
        },
    )
}

/** Documents every permission [group] declares, in declaration order; see the overload taking permissions. */
@SculkExperimental
public fun DocsManifest.Builder.permissions(group: PermissionGroup, history: Map<String, DocsHistory> = emptyMap()) {
    permissions(group.permissions, history)
}
