package studio.sculk.item

import io.papermc.paper.registry.RegistryAccess
import io.papermc.paper.registry.RegistryKey
import net.kyori.adventure.key.Key
import net.kyori.adventure.key.Keyed
import org.bukkit.Sound
import studio.sculk.annotation.SculkInternal
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap

/**
 * The sound members of item components, which take and return a `Key` up to Paper 26.3 and an
 * `org.bukkit.Sound` from 26.4. Main code and the adapters compile against APIs with `Key`, so each
 * member is found by name on its API interface, once. Not API.
 */
@SculkInternal
public object ComponentSounds {
    private val soundTypes = setOf(Key::class.java, Sound::class.java)
    private val setters = ConcurrentHashMap<Pair<Class<*>, String>, Method>()
    private val getters = ConcurrentHashMap<Pair<Class<*>, String>, Method>()

    // Sound.create(Key, Float) makes an unregistered sound event, such as one a resource pack adds.
    private val inline: Method? by lazy {
        runCatching { Sound::class.java.getMethod("create", Key::class.java, Class.forName("java.lang.Float")) }.getOrNull()
    }
    private val location: Method? by lazy { runCatching { Sound::class.java.getMethod("location") }.getOrNull() }

    /** Calls [owner]'s one-argument member [name] on [receiver] (null for a static factory) with [sound]; returns its result. */
    public fun set(owner: Class<*>, receiver: Any?, name: String, sound: Key): Any? {
        val member = setters.computeIfAbsent(owner to name) {
            owner.methods.firstOrNull { it.name == name && it.parameterCount == 1 && it.parameterTypes[0] in soundTypes }
                ?: throw NoSuchMethodException("${owner.name}.$name takes neither a Key nor a Sound on this server")
        }
        val argument: Any = if (member.parameterTypes[0] == Key::class.java) sound else sound(sound)
        return member.invoke(receiver, argument)
    }

    /** The sound event [owner]'s getter [name] returns for [receiver], or null when it is unset. */
    public fun get(owner: Class<*>, receiver: Any, name: String): Key? {
        val member = getters.computeIfAbsent(owner to name) { owner.getMethod(name) }
        return when (val value = member.invoke(receiver)) {
            null -> null

            is Key -> value

            // An inline sound has no registry key; its location is the sound event it plays.
            is Sound -> location?.invoke(value) as? Key ?: (value as Keyed).key()

            else -> throw IllegalStateException("${owner.name}.$name returned a ${value.javaClass.name}, not a sound")
        }
    }

    private fun sound(key: Key): Sound = RegistryAccess.registryAccess().getRegistry(RegistryKey.SOUND_EVENT).get(key)
        ?: inline?.invoke(null, key, null) as? Sound
        ?: throw IllegalArgumentException("no sound event ${key.asString()} is registered")
}
