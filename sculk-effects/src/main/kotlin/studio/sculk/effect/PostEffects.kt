package studio.sculk.effect

import net.kyori.adventure.key.Key
import org.bukkit.entity.Player
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental

/**
 * A full-screen post-processing shader by its [key] in the client's `post_effect` resources, such as
 * the green tint of spectating a creeper. The server does not check the key: a resource pack may add
 * effects, and a key the client lacks draws nothing on it.
 */
@SculkExperimental
public class PostEffect(key: Key) {
    // Adventure's own Key and Paper's NamespacedKey do not promise to equal each other.
    public val key: Key = Key.key(key.namespace(), key.value())

    override fun equals(other: Any?): Boolean = other is PostEffect && other.key == key

    override fun hashCode(): Int = key.hashCode()

    override fun toString(): String = key.asString()

    @SculkExperimental
    public companion object {
        /** The green tint and pixelation of spectating a creeper. */
        public val CREEPER: PostEffect = PostEffect(Key.key("creeper"))

        /** The split, many-eyed view of spectating a spider. */
        public val SPIDER: PostEffect = PostEffect(Key.key("spider"))

        /** Inverted colours, as when spectating an enderman. */
        public val INVERT: PostEffect = PostEffect(Key.key("invert"))

        /** The blur behind menus. */
        public val BLUR: PostEffect = PostEffect(Key.key("blur"))

        /** The effect [text] names, `minecraft:` when it has no namespace, or [SculkFailure.InvalidInput] for a malformed key. */
        public fun parse(text: String): SculkResult<PostEffect> = keyOrNull(text)?.let { SculkResult.success(PostEffect(it)) }
            ?: SculkFailure.InvalidInput("post effect", "a key such as minecraft:invert", "'$text'")
    }
}

/**
 * Full-screen effects per player, through Paper's `PlayerPostEffects` (Minecraft 26.3). Each player
 * keeps a list of effects drawn one over another; this plugin adds to it and removes only what it
 * added, so another plugin's or `/posteffect`'s effects stay.
 *
 * An effect lasts until its handle closes, [clear] runs, the player leaves, or the scope given to
 * `Effects` closes. Minecraft saves a player's effects with the player, so Sculk removes its own
 * before a leaving player is saved; a crash can still leave one in the player's last autosave.
 *
 * Thread-safe; every call returns at once and the change reaches the player on their own thread
 * within a tick. Where the server's API has no post effects (before 26.3), [isAvailable] is false and
 * [show] returns [SculkFailure.UnsupportedCapability].
 */
@SculkExperimental
public interface PostEffects {
    /** Whether this server can show post effects. */
    public val isAvailable: Boolean

    /**
     * Shows [effect] to [player] until the returned handle closes. Showing an effect twice needs two
     * closes; an effect the player already has from elsewhere is left to its owner.
     */
    public fun show(player: Player, effect: PostEffect): SculkResult<SculkHandle>

    /** The effects this plugin shows [player], in the order first shown. */
    public fun shownTo(player: Player): List<PostEffect>

    /** Removes every effect this plugin shows [player]; their handles then do nothing. */
    public fun clear(player: Player)
}

// Checked before Key.key, which reports some invalid keys with StringIndexOutOfBoundsException while building its message.
internal fun keyOrNull(text: String): Key? = text.trim().takeIf(Key::parseable)?.let(Key::key)
