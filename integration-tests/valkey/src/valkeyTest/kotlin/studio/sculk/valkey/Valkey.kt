package studio.sculk.valkey

import io.lettuce.core.RedisClient
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import java.io.Serializable
import org.testcontainers.containers.GenericContainer
import org.testcontainers.utility.DockerImageName
import studio.sculk.Secret
import studio.sculk.cache.valkey.CacheSigning
import studio.sculk.cache.valkey.ValkeyCodec
import studio.sculk.getOrThrow

/** One Valkey server for every suite in the JVM, started on first use; Testcontainers removes it when the JVM exits. */
object Valkey {
    // An exact tag: a moving one would change the server under the suite without a commit.
    private const val IMAGE = "valkey/valkey:8.1.12"

    private val container: GenericContainer<*> by lazy {
        GenericContainer(DockerImageName.parse(IMAGE)).withExposedPorts(6379).also { it.start() }
    }

    fun client(): RedisClient = RedisClient.create("redis://${container.host}:${container.getMappedPort(6379)}")

    val signing: CacheSigning = CacheSigning.of(Secret("a-cache-secret-of-at-least-thirty-two-bytes")).getOrThrow()
}

/** Java serialization, so the contract's generic caches need no serializer per type; test code only. */
@Suppress("UNCHECKED_CAST")
fun <T : Any> javaCodec(): ValkeyCodec<T> = object : ValkeyCodec<T> {
    override fun encode(value: T): ByteArray =
        ByteArrayOutputStream().also { bytes -> ObjectOutputStream(bytes).use { it.writeObject(value as Serializable) } }.toByteArray()

    override fun decode(bytes: ByteArray): T = ObjectInputStream(ByteArrayInputStream(bytes)).use { it.readObject() as T }
}
