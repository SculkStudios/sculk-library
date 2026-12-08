package studio.sculk.network

import studio.sculk.Secret
import studio.sculk.annotation.SculkExperimental
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.PublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * This node's own signing key and every other node's public key, for networks where a node that
 * holds the shared secret is not trusted to speak for the others.
 *
 * With the shared secret alone, any node can sign a frame in any node's name, so a frame's sender is
 * only as trustworthy as the least trusted node; over plugin messaging the proxy checks senders, but
 * over Valkey nothing does. With an identity, every frame is also signed with the sender's own
 * Ed25519 key, and a receiver accepts it only when the signature matches the key [peers] holds for
 * the sender it names. A node knows only its own private key, so a compromised backend can no longer
 * speak as the proxy. Every node of a network uses an identity or none does: the two kinds of frame
 * are refused by each other.
 *
 * [privateKey] is this node's key as [generate] prints it (base64 PKCS#8); [peers] maps each other
 * node's name to its public key (base64 X.509). A node missing from [peers] is not heard. Throws
 * [IllegalArgumentException] for a key that does not parse as Ed25519 or a name that is not a node
 * name.
 */
@SculkExperimental
public class NodeIdentity(privateKey: Secret, peers: Map<String, String>) {
    internal val signingKey: PrivateKey = parse("the private key") {
        KeyFactory.getInstance(ALGORITHM).generatePrivate(PKCS8EncodedKeySpec(decode(privateKey.reveal())))
    }

    internal val peerKeys: Map<String, PublicKey> = peers.mapValues { (node, key) ->
        NetworkSettings.requireNodeName(node)
        parse("the public key of $node") { KeyFactory.getInstance(ALGORITHM).generatePublic(X509EncodedKeySpec(decode(key))) }
    }

    override fun toString(): String = "NodeIdentity(peers=${peerKeys.keys.sorted()})"

    @SculkExperimental
    public companion object {
        internal const val ALGORITHM = "Ed25519"

        /** A new key pair for one node: keep [NodeKeyPair.privateKey] on that node and give the public key to every other. */
        public fun generate(): NodeKeyPair {
            val pair = KeyPairGenerator.getInstance(ALGORITHM).generateKeyPair()
            val encoder = Base64.getEncoder()
            return NodeKeyPair(Secret(encoder.encodeToString(pair.private.encoded)), encoder.encodeToString(pair.public.encoded))
        }

        private fun decode(text: String): ByteArray = try {
            Base64.getDecoder().decode(text.trim())
        } catch (error: IllegalArgumentException) {
            throw IllegalArgumentException("A node key is base64, as NodeIdentity.generate prints it.", error)
        }

        private inline fun <T> parse(what: String, block: () -> T): T = try {
            block()
        } catch (error: GeneralSecurityException) {
            throw IllegalArgumentException("$what is not an Ed25519 key as NodeIdentity.generate prints it.", error)
        }
    }
}

/** A node's key pair from [NodeIdentity.generate], both base64. */
@SculkExperimental
public class NodeKeyPair(public val privateKey: Secret, public val publicKey: String) {
    override fun toString(): String = "NodeKeyPair(publicKey=$publicKey)"
}
