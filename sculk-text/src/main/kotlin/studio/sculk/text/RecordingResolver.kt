package studio.sculk.text

import net.kyori.adventure.text.minimessage.Context
import net.kyori.adventure.text.minimessage.tag.Tag
import net.kyori.adventure.text.minimessage.tag.resolver.ArgumentQueue
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import studio.sculk.annotation.SculkInternal

/**
 * Records into [used] which of [delegate]'s tags a render resolved, calling [watch] with each before its value
 * is read, so a change that lands during the render is never missed. Confined to one render. Not API.
 */
@SculkInternal
public class RecordingResolver(
    private val delegate: TagResolver,
    private val used: MutableSet<String>,
    private val watch: (String) -> Unit = {},
) : TagResolver {
    override fun resolve(name: String, arguments: ArgumentQueue, ctx: Context): Tag? {
        if (delegate.has(name)) {
            watch(name)
            used += name
        }
        return delegate.resolve(name, arguments, ctx)
    }

    override fun has(name: String): Boolean = delegate.has(name)
}
