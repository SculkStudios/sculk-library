package studio.sculk.npc

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import studio.sculk.SculkHandle
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.CoroutineContext

/** One NPC and button, which a player's click cooldown counts on its own. */
internal data class NpcClickKey(val npc: UUID, val button: NpcClick.Button)

/** A chunk an NPC keeps loaded, and [ticket], which lets go of it once however often it is closed. */
internal class ChunkHold(val world: UUID, val x: Int, val z: Int, val ticket: SculkHandle)

/**
 * Player skins by UUID, each looked up once however many NPCs wear it. A lookup that finds nothing
 * or fails is forgotten, so the next NPC asks again. Thread-safe.
 */
internal class SkinCache(
    private val scope: CoroutineScope,
    private val context: CoroutineContext,
    private val lookup: suspend (UUID) -> SkinTexture?,
) {
    private val resolved = ConcurrentHashMap<UUID, SkinTexture>()
    private val pending = ConcurrentHashMap<UUID, Deferred<SkinTexture?>>()

    /** The texture for [skin] when it is known without a lookup. */
    fun known(skin: Skin): SkinTexture? = when (skin) {
        is Skin.Textures -> SkinTexture(skin.value, skin.signature)
        is Skin.OfPlayer -> resolved[skin.uuid]
        Skin.Default -> null
    }

    /** The texture of [uuid]'s skin, looking it up unless another caller already is. */
    suspend fun resolve(uuid: UUID): SkinTexture? {
        resolved[uuid]?.let { return it }
        val created = scope.async(context, CoroutineStart.LAZY) { lookup(uuid) }
        val lookingUp = pending.putIfAbsent(uuid, created)
        if (lookingUp != null) created.cancel() else created.start()
        val deferred = lookingUp ?: created
        return try {
            deferred.await().also { texture -> if (texture != null) resolved[uuid] = texture }
        } finally {
            // A caller cancelled while waiting leaves the entry to the next caller, who finds it complete.
            if (deferred.isCompleted) pending.remove(uuid, deferred)
        }
    }
}

/** The candidate [distanceSquared] puts nearest within [range], skipping those it maps to null. */
internal fun <T> nearestWithin(range: Double, candidates: Iterable<T>, distanceSquared: (T) -> Double?): T? {
    var best: T? = null
    var bestDistance = range * range
    for (candidate in candidates) {
        val distance = distanceSquared(candidate) ?: continue
        if (distance <= bestDistance) {
            best = candidate
            bestDistance = distance
        }
    }
    return best
}
