package studio.sculk.profile

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import studio.sculk.annotation.SculkExperimental
import java.util.Base64
import java.util.UUID

/**
 * A Minecraft account: its [id], its current [name] in the case the account chose, and its skin
 * [textures] when the lookup that found it read them (`Profiles.findProfile` does; a name lookup does not).
 */
@SculkExperimental
public class MojangProfile(public val id: UUID, public val name: String, public val textures: SkinTextures? = null) {
    override fun equals(other: Any?): Boolean = other is MojangProfile && other.id == id && other.name == name && other.textures == textures

    override fun hashCode(): Int = (id.hashCode() * 31 + name.hashCode()) * 31 + textures.hashCode()

    override fun toString(): String = "MojangProfile($id, $name${if (textures == null) "" else ", textures"})"
}

/**
 * An account's `textures` profile property: the Base64 [value] Mojang serves and, when Mojang signed
 * it, its [signature]. These two strings are what a player head, an NPC and a profile packet take; some
 * clients refuse unsigned textures, so keep the signature with the value.
 */
@SculkExperimental
public class SkinTextures(public val value: String, public val signature: String? = null) {
    private val decoded: JsonObject? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        runCatching { Json.parseToJsonElement(String(Base64.getDecoder().decode(value), Charsets.UTF_8)) as? JsonObject }.getOrNull()
    }

    private fun texture(kind: String): JsonObject? = ((decoded?.get("textures") as? JsonObject)?.get(kind)) as? JsonObject

    /** The skin image on `textures.minecraft.net`, or null when the account wears a default skin or [value] is unreadable. */
    public val skinUrl: String? get() = (texture("SKIN")?.get("url") as? JsonPrimitive)?.contentOrNull

    /** The cape image, or null when the account shows none. */
    public val capeUrl: String? get() = (texture("CAPE")?.get("url") as? JsonPrimitive)?.contentOrNull

    /** Whether the skin is drawn on the slim, three-pixel-armed model. */
    public val slim: Boolean
        get() = ((texture("SKIN")?.get("metadata") as? JsonObject)?.get("model") as? JsonPrimitive)?.contentOrNull == "slim"

    override fun equals(other: Any?): Boolean = other is SkinTextures && other.value == value && other.signature == signature

    override fun hashCode(): Int = value.hashCode() * 31 + signature.hashCode()

    override fun toString(): String = "SkinTextures(${skinUrl ?: "no skin"}${if (signature == null) ", unsigned" else ", signed"})"
}
