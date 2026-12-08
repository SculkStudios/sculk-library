package docs.pages.guides_permissions

import docs.given.unreachable
import studio.sculk.permission.Permission
import studio.sculk.permission.PermissionDefault
import studio.sculk.permission.PermissionGroup
import studio.sculk.permission.PermissionResolver

internal object ShopPermissions : PermissionGroup("shop") {
    val buy = permission("buy", "Buy from the shop", PermissionDefault.EVERYONE)
    val admin = permission("admin", "Change prices and stock")
    val restock = permission("restock", "Restock the shop", PermissionDefault.EVERYONE)
}

internal object Perms {
    val FLY = Permission("example.fly")
    val ADMIN = Permission("example.*", children = mapOf("example.fly" to true))
}

/** Whatever answers the subject's own values: a permission plugin, a database. */
internal interface ValueProvider {
    fun valueOf(node: String): Boolean?
}

internal val provider: ValueProvider get() = unreachable()
