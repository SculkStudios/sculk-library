package studio.sculk.votifier

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.flatMap
import studio.sculk.map
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAKeyGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import kotlin.io.path.exists
import kotlin.io.path.readText

/**
 * The RSA-2048 key pair of Votifier protocol v1: a server list encrypts each vote with [publicKey]
 * and only this pair's private key reads it. Immutable; [toString] shows a fingerprint of the
 * public key and never the private one.
 *
 * On disk a pair is the layout NuVotifier and the original Votifier share: a directory holding
 * `public.key` (base64 of the X.509 encoding) and `private.key` (base64 of the PKCS#8 encoding), so
 * a plugin can [load] the pair a server already gave its lists, from `plugins/Votifier/rsa`, and
 * NuVotifier can read a pair [save] wrote.
 */
@SculkExperimental
public class VotifierKeys private constructor(
    /** The key the server lists encrypt with; safe to share. */
    public val publicKey: RSAPublicKey,
    internal val privateKey: RSAPrivateKey,
) {
    /** [publicKey] as a voting site asks for it: base64 of its X.509 encoding, on one line. */
    public val publicKeyText: String get() = Base64.getEncoder().encodeToString(publicKey.encoded)

    /** The first eight bytes of the SHA-256 of [publicKey], in hex: enough to tell two pairs apart in a log. */
    public val fingerprint: String
        get() = MessageDigest.getInstance("SHA-256").digest(publicKey.encoded).take(FINGERPRINT_BYTES)
            .joinToString("") { "%02x".format(it) }

    /**
     * Writes the pair into [directory] as `public.key` and `private.key`, creating the directory and
     * replacing files already there. The private key file is readable by its owner only where the
     * file system has POSIX permissions.
     */
    public fun save(directory: Path): SculkResult<Unit> = SculkResult.catching("save the Votifier keys to $directory") {
        Files.createDirectories(directory)
        write(directory.resolve(PUBLIC_KEY_FILE), publicKeyText, ownerOnly = false)
        write(directory.resolve(PRIVATE_KEY_FILE), Base64.getEncoder().encodeToString(privateKey.encoded), ownerOnly = true)
    }

    override fun equals(other: Any?): Boolean = other is VotifierKeys && other.publicKey == publicKey && other.privateKey == privateKey

    override fun hashCode(): Int = publicKey.hashCode()

    override fun toString(): String = "VotifierKeys(RSA-$KEY_BITS, $fingerprint)"

    @SculkExperimental
    public companion object {
        /** The file holding the public key in a key directory. */
        public const val PUBLIC_KEY_FILE: String = "public.key"

        /** The file holding the private key in a key directory. */
        public const val PRIVATE_KEY_FILE: String = "private.key"

        /** The only key size protocol v1 has: every vote is one 256-byte block. */
        public const val KEY_BITS: Int = 2048

        private const val FINGERPRINT_BYTES = 8

        /** A new random pair, with the public exponent 65537 as NuVotifier uses. */
        public fun generate(): VotifierKeys {
            val generator = KeyPairGenerator.getInstance("RSA")
            generator.initialize(RSAKeyGenParameterSpec(KEY_BITS, RSAKeyGenParameterSpec.F4))
            val pair = generator.generateKeyPair()
            return VotifierKeys(pair.public as RSAPublicKey, pair.private as RSAPrivateKey)
        }

        /**
         * The pair [keyPair] holds, or `SculkFailure.InvalidInput` when it is not RSA-2048 or its two
         * keys do not belong together.
         */
        public fun of(keyPair: KeyPair): SculkResult<VotifierKeys> = of(keyPair.public, keyPair.private, "the key pair")

        /**
         * The pair written as text: each key PEM-armoured (`-----BEGIN PUBLIC KEY-----`,
         * `-----BEGIN PRIVATE KEY-----`) or bare base64, as NuVotifier's files hold them. A key that
         * does not read is `SculkFailure.InvalidInput`, which never repeats the key's text.
         */
        public fun parse(publicKey: String, privateKey: String): SculkResult<VotifierKeys> = decode(publicKey, privateKey, "the key text")

        /**
         * Reads `public.key` and `private.key` from [directory], such as `plugins/Votifier/rsa` for the
         * keys NuVotifier made. A missing file or one that does not read is a failure.
         */
        public fun load(directory: Path): SculkResult<VotifierKeys> {
            val publicFile = directory.resolve(PUBLIC_KEY_FILE)
            val privateFile = directory.resolve(PRIVATE_KEY_FILE)
            return SculkResult.catching("read the Votifier keys in $directory") { publicFile.readText() to privateFile.readText() }
                .flatMap { (publicText, privateText) -> decode(publicText, privateText, directory.toString()) }
        }

        /**
         * Reads the pair in [directory] when both files are there, or generates one and saves it there
         * when neither is. One file without the other is a failure, so a half-copied pair is never
         * replaced by a new one the lists do not know.
         */
        public fun loadOrGenerate(directory: Path): SculkResult<VotifierKeys> {
            val publicThere = directory.resolve(PUBLIC_KEY_FILE).exists()
            val privateThere = directory.resolve(PRIVATE_KEY_FILE).exists()
            return when {
                publicThere && privateThere -> load(directory)

                publicThere || privateThere -> SculkFailure.InvalidInput(
                    location = directory.toString(),
                    expected = "both $PUBLIC_KEY_FILE and $PRIVATE_KEY_FILE, or neither",
                    received = "only ${if (publicThere) PUBLIC_KEY_FILE else PRIVATE_KEY_FILE}",
                    hint = "Restore the missing file, or remove the other one to generate a new pair and give the lists its public key.",
                )

                else -> generate().let { keys -> keys.save(directory).map { keys } }
            }
        }

        private fun decode(publicText: String, privateText: String, location: String): SculkResult<VotifierKeys> {
            val factory = KeyFactory.getInstance("RSA")
            val publicKey = bytes(publicText, "PUBLIC KEY")?.let { encoded ->
                try {
                    factory.generatePublic(X509EncodedKeySpec(encoded))
                } catch (_: GeneralSecurityException) {
                    null
                }
            } ?: return unreadable(location, "public key", "base64 or PEM of an X.509 RSA public key")
            val privateKey = bytes(privateText, "PRIVATE KEY")?.let { encoded ->
                try {
                    factory.generatePrivate(PKCS8EncodedKeySpec(encoded))
                } catch (_: GeneralSecurityException) {
                    null
                }
            } ?: return unreadable(location, "private key", "base64 or PEM of a PKCS#8 RSA private key")
            return of(publicKey, privateKey, location)
        }

        // Accepts the bare base64 Votifier writes and PEM armour around it; never echoes the text, which may be a private key.
        private fun bytes(text: String, label: String): ByteArray? {
            val body = text.trim().removePrefix("-----BEGIN $label-----").substringBefore("-----END $label-----")
            if (body.contains("-----")) return null
            return try {
                Base64.getMimeDecoder().decode(body.filterNot { it.isWhitespace() })
            } catch (_: IllegalArgumentException) {
                null
            }
        }

        private fun unreadable(location: String, what: String, expected: String): SculkFailure = SculkFailure.InvalidInput(
            location = location,
            expected = expected,
            received = "a $what that does not read",
            hint = "A key beginning -----BEGIN RSA PRIVATE KEY----- is PKCS#1: convert it with " +
                "'openssl pkcs8 -topk8 -nocrypt', or let the plugin generate a new pair.",
        )

        private fun of(publicKey: PublicKey, privateKey: PrivateKey, location: String): SculkResult<VotifierKeys> {
            if (publicKey !is RSAPublicKey || privateKey !is RSAPrivateKey) {
                return SculkFailure.InvalidInput(location, "an RSA key pair", "${publicKey.algorithm} and ${privateKey.algorithm} keys")
            }
            if (publicKey.modulus.bitLength() != KEY_BITS) {
                return SculkFailure.InvalidInput(location, "a $KEY_BITS-bit RSA key", "a ${publicKey.modulus.bitLength()}-bit key")
            }
            if (publicKey.modulus != privateKey.modulus) {
                return SculkFailure.InvalidInput(location, "a public and a private key of one pair", "keys of two different pairs")
            }
            return SculkResult.Success(VotifierKeys(publicKey, privateKey))
        }

        // Written beside the target and moved over it, so a crash never leaves half a key.
        private fun write(target: Path, text: String, ownerOnly: Boolean) {
            val temporary = Files.createTempFile(target.parent, ".${target.fileName}", ".tmp")
            try {
                if (ownerOnly) narrowToOwner(temporary)
                Files.writeString(temporary, text)
                try {
                    Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING)
                }
            } finally {
                Files.deleteIfExists(temporary)
            }
        }

        private fun narrowToOwner(file: Path) {
            try {
                Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"))
            } catch (_: UnsupportedOperationException) {
                // Windows keeps the folder's ACL; there is no POSIX mode to narrow.
            } catch (_: IOException) {
                // Narrowing is best effort; the plugin folder's own permissions still apply.
            }
        }
    }
}
