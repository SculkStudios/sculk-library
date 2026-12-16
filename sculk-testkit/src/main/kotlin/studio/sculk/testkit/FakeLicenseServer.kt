package studio.sculk.testkit

import kotlinx.coroutines.awaitCancellation
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import studio.sculk.annotation.SculkExperimental
import studio.sculk.licensing.LicenseProduct
import studio.sculk.licensing.LicenseResponse
import studio.sculk.licensing.LicenseTransport
import studio.sculk.time.SculkClock
import java.net.URI
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.time.Instant
import java.util.Base64
import java.util.HexFormat
import kotlin.time.Duration

/** An in-memory transport with a fresh test root and signing key. No real server or plugin credentials are needed. */
@SculkExperimental
public class FakeLicenseServer(private val clock: SculkClock = SculkClock.SYSTEM) : LicenseTransport {
    /** Selects one change to an otherwise valid answer. */
    @SculkExperimental
    public enum class Tamper { WrongNonce, WrongProduct, WrongInstall, WrongKeyFp, BadSignature, UnknownRoot, RevokedKid, EditedPayload }

    private val root = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
    private val signer = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()

    @Volatile
    private var mode: (suspend (URI, ByteArray) -> LicenseResponse)? = null

    /** The short name of this test server's online key. */
    public val kid: String = "test-online"

    /** Builds a product that trusts only this instance's test root. */
    public fun product(
        id: String = "example",
        revokedKids: Set<String> = emptySet(),
        endpoints: List<String> = listOf("https://license.invalid"),
        checksEnd: Instant = Instant.MAX,
        helpUrl: String? = null,
    ): LicenseProduct = LicenseProduct(
        id,
        "Example",
        mapOf("test-root" to publicKey(root)),
        revokedKids,
        endpoints,
        checksEnd,
        "test",
        helpUrl,
    )

    /** Returns to normal service, optionally issuing shorter leases or notices. */
    public fun accept(leaseHours: Int = 72, renewHours: Int = 12, notices: List<String> = emptyList()): FakeLicenseServer = apply {
        mode = { uri, bytes -> reply(uri, bytes, leaseHours = leaseHours, renewHours = renewHours, notices = notices) }
    }

    /** Sends a signed refusal with a wire code and its support reference. */
    public fun refuse(code: String, lk: String, status: Int = 403, message: String = "Contact support."): FakeLicenseServer = apply {
        mode = { uri, bytes -> reply(uri, bytes, code = code, lk = lk, status = status, message = message) }
    }

    /** Changes every subsequent answer until the next mode is selected. */
    public fun tamper(change: Tamper): FakeLicenseServer = apply {
        mode = { uri, bytes -> reply(uri, bytes, change) }
    }

    /** Simulates a status without an answer, optionally with a retry delay. */
    public fun failWith(status: Int, retryAfter: Duration? = null): FakeLicenseServer = apply {
        mode = { _, _ -> LicenseResponse(status, retryAfter = retryAfter) }
    }

    /** Returns an unsigned error document. */
    public fun unsignedRefusal(status: Int): FakeLicenseServer = apply {
        mode = { _, _ -> LicenseResponse(status, """{"error":{"code":"key_revoked"}}""".encodeToByteArray()) }
    }

    /** Suspends every request until the caller cancels it. */
    public fun hang(): FakeLicenseServer = apply { mode = { _, _ -> awaitCancellation() } }

    override suspend fun post(endpoint: URI, body: ByteArray): LicenseResponse = mode?.invoke(endpoint, body) ?: reply(endpoint, body)

    private fun reply(
        endpoint: URI,
        body: ByteArray,
        change: Tamper? = null,
        code: String? = null,
        lk: String = "",
        message: String = "",
        status: Int = 200,
        leaseHours: Int = 72,
        renewHours: Int = 12,
        notices: List<String> = emptyList(),
    ): LicenseResponse {
        val request = Json.parseToJsonElement(body.decodeToString()).jsonObject
        fun field(name: String) = request.getValue(name).jsonPrimitive.content
        val now = clock.now().epochSecond
        val cert = buildJsonObject {
            put("typ", "keycert")
            put("env", "test")
            put("kid", kid)
            put("pub", publicKey(signer))
            put("nbf", now - 60)
            put("exp", now + 86400)
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(field("key").encodeToByteArray())
        val payload = buildJsonObject {
            put("kid", kid)
            put("iat", now)
            put("req", if (change == Tamper.WrongNonce) "different" else field("nonce"))
            put("product", if (change == Tamper.WrongProduct) "other-product" else field("product"))
            put("install_id", if (change == Tamper.WrongInstall) "different" else field("install_id"))
            put("key_fp", if (change == Tamper.WrongKeyFp) "000000000000" else HexFormat.of().formatHex(digest, 0, 6))
            when {
                code != null -> {
                    put("typ", "refusal")
                    put("code", code)
                    put("lk", lk)
                    put("msg", message)
                    put("retry", false)
                }

                endpoint.path.endsWith("/deactivate") -> put("typ", "deactivated")

                else -> {
                    put("typ", "lease")
                    put("licence", "lic_01JF8ZK3Q4")
                    putJsonObject("ent") {
                        put("major_min", 0)
                        put("major_max", JsonNull)
                        putJsonArray("features") {}
                    }
                    putJsonObject("lease") {
                        put("renew_after", now + renewHours * 3600L)
                        put("not_after", now + leaseHours * 3600L)
                    }
                    putJsonArray("notices") { notices.forEach { add(JsonPrimitive(it)) } }
                }
            }
        }.toString().encodeToByteArray()
        val signature = sign(signer, "response", payload)
        if (change == Tamper.BadSignature) signature[0] = signature[0].inc()
        val envelope = buildJsonObject {
            put("v", 1)
            put("kc", wrap(cert, "keycert", change == Tamper.UnknownRoot))
            putJsonArray("rev") {
                if (change == Tamper.RevokedKid) {
                    val statement = buildJsonObject {
                        put("typ", "revocation")
                        put("revoked_kid", kid)
                        put("at", now)
                    }
                    add(JsonPrimitive(wrap(statement, "revocation")))
                }
            }
            put("payload", encode(if (change == Tamper.EditedPayload) payload + 32.toByte() else payload))
            put("sig", encode(signature))
        }
        return LicenseResponse(status, envelope.toString().encodeToByteArray())
    }

    private fun wrap(document: JsonObject, domain: String, unknown: Boolean = false): String {
        val bytes = document.toString().encodeToByteArray()
        val wrapper = buildJsonObject {
            put("r", if (unknown) "test-unknown" else "test-root")
            put("c", encode(bytes))
            put("s", encode(sign(root, domain, bytes)))
        }
        return encode(wrapper.toString().encodeToByteArray())
    }

    private fun sign(pair: KeyPair, domain: String, bytes: ByteArray): ByteArray = Signature.getInstance("Ed25519").run {
        initSign(pair.private)
        update("sculk-licensing/v1/$domain\n".encodeToByteArray())
        update(bytes)
        sign()
    }

    private fun publicKey(pair: KeyPair): String = encode(pair.public.encoded.takeLast(32).toByteArray())

    private fun encode(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
}
