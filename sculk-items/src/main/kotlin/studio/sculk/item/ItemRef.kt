@file:OptIn(SculkExperimental::class)

package studio.sculk.item

import net.kyori.adventure.key.Key
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.getOrNull

/**
 * An item named in configuration: a vanilla item (`diamond`, `minecraft:diamond`), one of your own
 * [ItemSpec]s (`shop:sculk_blade`) or a custom-item plugin's (`nexo:ruby`, `iasurvival:ruby`).
 * [CustomItems.create] turns it into a stack and [CustomItems.matches] tests a stack against it,
 * whichever of these it names. Equal by [key].
 */
@SculkExperimental
public class ItemRef private constructor(public val key: Key) {
    /** Whether this names a vanilla item, in the `minecraft` namespace. */
    public val isVanilla: Boolean get() = key.namespace() == Key.MINECRAFT_NAMESPACE

    override fun equals(other: Any?): Boolean = other is ItemRef && other.key == key

    override fun hashCode(): Int = key.hashCode()

    override fun toString(): String = key.asString()

    @SculkExperimental
    public companion object {
        /** The item [key] names. */
        public fun of(key: Key): ItemRef = ItemRef(key)

        /**
         * The item [text] names, with `minecraft` as the namespace when it has none. Vanilla names are
         * read as `Registries.parse` reads them, so `DIAMOND_SWORD`, `Diamond Sword` and pre-1.13
         * constant names find their items; a vanilla name this server lacks is kept as its key, for
         * [CustomItems.create] to report. Text that is not a valid key is an [SculkFailure.InvalidInput].
         */
        public fun parse(text: String): SculkResult<ItemRef> {
            val trimmed = text.trim()
            if (!trimmed.contains(':') || trimmed.startsWith("minecraft:", ignoreCase = true)) {
                VanillaItems.names.resolve(trimmed).getOrNull()?.let { return SculkResult.success(ItemRef(it)) }
            }
            val namespaced = if (':' in trimmed) trimmed else "${Key.MINECRAFT_NAMESPACE}:$trimmed"
            val namespace = namespaced.substringBefore(':')
            val value = namespaced.substringAfter(':')
            if (namespace.isEmpty() || value.isEmpty() || !Key.parseableNamespace(namespace) || !Key.parseableValue(value)) {
                return SculkFailure.InvalidInput("item", "an item id such as diamond or nexo:ruby", "'$text'")
            }
            return SculkResult.success(ItemRef(Key.key(namespace, value)))
        }
    }
}
