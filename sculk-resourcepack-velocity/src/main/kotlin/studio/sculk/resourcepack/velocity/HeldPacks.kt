package studio.sculk.resourcepack.velocity

import studio.sculk.resourcepack.PackDescriptor
import java.util.UUID

/** A pack Velocity records for a player, reduced to what [clash] compares. [sha1] is lower-case hex, or null when the offer had none. */
internal class HeldPack(val id: UUID, val sha1: String?, val fromBackend: Boolean, val applied: Boolean)

/** Why a proxy pack cannot be offered as a new attempt to a player holding [HeldPack]s. */
internal sealed interface Clash {
    /** A backend sent a pack with this id; the client would replace one with the other. */
    data object BackendId : Clash

    /** The proxy pack itself, same id and content, is already applied; Velocity refuses to send it again. */
    data object AlreadyLoaded : Clash

    /** Pack [id] with the same content is already applied; Velocity refuses a second pack with an applied hash. */
    data class SameContent(val id: UUID) : Clash
}

/** What stands in the way of offering [pack] to a player who holds [held], or null when nothing does. */
internal fun clash(pack: PackDescriptor, held: List<HeldPack>): Clash? {
    if (held.any { it.id == pack.id && it.fromBackend }) return Clash.BackendId
    val sameContent = held.firstOrNull { it.applied && it.sha1 == pack.sha1.hex } ?: return null
    return if (sameContent.id == pack.id) Clash.AlreadyLoaded else Clash.SameContent(sameContent.id)
}
