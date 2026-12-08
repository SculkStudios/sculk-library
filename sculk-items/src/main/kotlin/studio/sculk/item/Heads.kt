@file:OptIn(SculkExperimental::class)

package studio.sculk.item

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import org.bukkit.Bukkit
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.ExecutionContext
import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.service
import java.util.Base64
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Head [Profile]s from the text people put in configuration files: a player name (`Notch`), a UUID
 * with or without dashes, a skin URL on `textures.minecraft.net` or its bare hash, or the Base64
 * `textures` value that head databases hand out. Parsing never touches the network; use a
 * [HeadResolver] when a name or UUID must show its skin from the first tick.
 */
@SculkExperimental
public object Heads {
    private const val TEXTURE_HOST = "textures.minecraft.net/texture/"
    private val NAME = Regex("[A-Za-z0-9_]{1,16}")
    private val HASH = Regex("[0-9a-fA-F]{32,64}")
    private val TEXTURE_URL = Regex("\"url\"\\s*:\\s*\"https?://$TEXTURE_HOST([0-9a-fA-F]+)\"")

    /**
     * The profile [text] names, or an [SculkFailure.InvalidInput]. Skin URLs on any host other than
     * `textures.minecraft.net` are refused, as the client refuses them.
     */
    public fun parse(text: String): SculkResult<Profile> {
        val value = text.trim()
        val hash = value.substringAfter("://", "").takeIf { it.startsWith(TEXTURE_HOST) }?.removePrefix(TEXTURE_HOST) ?: value
        return when {
            value.matches(NAME) -> SculkResult.success(Profile(name = value))
            uuid(value) != null -> SculkResult.success(Profile(uuid = uuid(value)))
            hash.matches(HASH) -> SculkResult.success(Profile(texture = texture(hash.lowercase(Locale.ROOT))))
            "://" in value -> refuse(value, "a skin URL on textures.minecraft.net")
            hashOf(value) != null -> SculkResult.success(Profile(texture = value))
            else -> refuse(value, null)
        }
    }

    /** The shortest text [parse] reads back as [profile]: its skin URL, Base64 texture, UUID or name; null for a signed texture. */
    public fun write(profile: Profile): String? = when {
        profile.signature != null -> null

        profile.texture != null -> hashOf(profile.texture)?.takeIf { texture(it) == profile.texture }?.let { "https://$TEXTURE_HOST$it" }
            ?: profile.texture.takeIf { profile.name == null && profile.uuid == null }

        profile.uuid != null -> profile.uuid.toString().takeIf { profile.name == null }

        else -> profile.name
    }

    /** The skin hash a Base64 `textures` value points at, or null when [texture] is not one. */
    internal fun hashOf(texture: String): String? {
        val json = runCatching { String(Base64.getDecoder().decode(texture), Charsets.UTF_8) }.getOrNull() ?: return null
        if ("\"textures\"" !in json) return null
        return TEXTURE_URL.find(json)?.groupValues?.get(1)?.lowercase(Locale.ROOT)
    }

    private fun texture(hash: String): String {
        val json = "{\"textures\":{\"SKIN\":{\"url\":\"http://$TEXTURE_HOST$hash\"}}}"
        return Base64.getEncoder().encodeToString(json.toByteArray(Charsets.UTF_8))
    }

    private fun uuid(text: String): UUID? {
        val dashed = if (text.length == 32 && text.all { it.isLetterOrDigit() }) {
            "${text.take(8)}-${text.substring(8, 12)}-${text.substring(12, 16)}-${text.substring(16, 20)}-${text.substring(20)}"
        } else {
            text
        }
        return if (dashed.length == 36) runCatching { UUID.fromString(dashed) }.getOrNull() else null
    }

    private fun refuse(text: String, expected: String?): SculkResult<Profile> = SculkFailure.InvalidInput(
        "head",
        expected ?: "a player name, a UUID, a skin URL or a Base64 texture",
        "'${text.take(64)}'",
    )
}

/**
 * Completes head profiles: looks a [Profile] with only a name or UUID up at Mojang and returns it
 * with its signed texture, so the head shows its skin from the first tick on every version.
 * `HeadResolver(runtime)` gives the plugin's one resolver; [studio.sculk.item.testing.FakeHeadResolver] stands in for tests.
 */
@SculkExperimental
public interface HeadResolver {
    /**
     * [profile] with its texture. A profile that already has one is returned as it is. Call from a
     * coroutine on any thread: the lookup runs on Sculk's async dispatcher, never on a tick thread, and
     * each name or UUID is looked up once while the runtime lives, however many callers ask at once.
     * An [SculkFailure.InvalidInput] for a player Mojang does not know, or an
     * [SculkFailure.OperationFailed] when the lookup itself fails; a failed lookup is retried on the next call.
     */
    public suspend fun resolve(profile: Profile): SculkResult<Profile>
}

/** The plugin's [HeadResolver], created on first use and living as long as [runtime]. */
@SculkExperimental
public fun HeadResolver(runtime: PaperRuntime): HeadResolver = runtime.service(HeadResolver::class) { PaperHeadResolver(runtime) }

private class PaperHeadResolver(private val runtime: PaperRuntime) : HeadResolver {
    private val lookups = ConcurrentHashMap<String, Deferred<SculkResult<Profile>>>()

    override suspend fun resolve(profile: Profile): SculkResult<Profile> {
        if (profile.texture != null) return SculkResult.success(profile)
        val key = profile.uuid?.toString() ?: profile.name.orEmpty().lowercase(Locale.ROOT)
        val created = runtime.scope.async(runtime.scope.execution.dispatcher(ExecutionContext.Async), CoroutineStart.LAZY) {
            lookUp(profile)
        }
        val running = lookups.putIfAbsent(key, created)
        if (running != null) created.cancel() else created.start()
        val lookup = running ?: created
        val result = lookup.await()
        if (result is SculkFailure) lookups.remove(key, lookup)
        return result
    }

    private fun lookUp(profile: Profile): SculkResult<Profile> = try {
        val player = Bukkit.createProfile(profile.uuid, profile.name)
        if (!player.complete(true, true)) {
            SculkFailure.InvalidInput("head", "a player Mojang knows", "'${profile.name ?: profile.uuid}'")
        } else {
            val textures = player.properties.firstOrNull { it.name == "textures" }
            if (textures == null) {
                SculkFailure.InvalidInput("head", "a player with a skin", "'${profile.name ?: profile.uuid}'")
            } else {
                SculkResult.success(Profile(player.name, player.id, textures.value, textures.signature))
            }
        }
    } catch (failure: Exception) {
        SculkFailure.OperationFailed("look up the head of ${profile.name ?: profile.uuid}", failure)
    }
}
