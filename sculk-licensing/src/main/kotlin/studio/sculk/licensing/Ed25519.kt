package studio.sculk.licensing

import studio.sculk.SculkResult
import java.math.BigInteger
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.HexFormat

internal object Ed25519 {
    private val prefix = HexFormat.of().parseHex("302a300506032b6570032100")
    private val order = BigInteger.ONE.shiftLeft(252) + BigInteger("27742317777372353535851937790883648493")
    private val prime = BigInteger.ONE.shiftLeft(255) - BigInteger.valueOf(19)
    private val smallOrderY = setOf(
        BigInteger.ZERO,
        BigInteger.ONE,
        prime - BigInteger.ONE,
        littleEndian(HexFormat.of().parseHex("26e8958fc2b227b045c3f489f2ef98f0d5dfac05d3c63339b13802886d53fc05")),
        littleEndian(HexFormat.of().parseHex("c7176a703d4dd84fba3c0b760d10670f2a2053fa2c39ccc64ec7fd7792ac037a")),
    )

    private fun littleEndian(bytes: ByteArray): BigInteger = BigInteger(1, bytes.reversedArray())

    fun spki(raw: ByteArray): ByteArray {
        require(raw.size == 32)
        return prefix + raw
    }

    fun validPoint(encoded: ByteArray): Boolean {
        if (encoded.size != 32) return false
        // The high bit is the sign of x. Both signs share the same y coordinate and order.
        val y = littleEndian(encoded).clearBit(255)
        return y < prime && y !in smallOrderY
    }

    fun canonicalS(signature: ByteArray): Boolean = signature.size == 64 && littleEndian(signature.copyOfRange(32, 64)) < order

    /** Exercises RFC 8032 section 7.1, test 1, on the same path as a received signature. */
    fun checkRuntime(): SculkResult<Unit> = SculkResult.catching("verify the Ed25519 test signature") {
        val key = HexFormat.of().parseHex("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a")
        val signature = HexFormat.of().parseHex(
            "e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e06522490155" +
                "5fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b",
        )
        check(verifySignature(key, byteArrayOf(), signature)) { "The runtime rejected a valid Ed25519 signature" }
    }

    fun verify(raw: ByteArray, message: ByteArray, signature: ByteArray): Boolean = try {
        verifySignature(raw, message, signature)
    } catch (_: Exception) {
        // Only the runtime check reports provider failures. A received signature still fails verification.
        false
    }

    private fun verifySignature(raw: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
        if (!canonicalS(signature) || !validPoint(raw) || !validPoint(signature.copyOfRange(0, 32))) return false
        val key = KeyFactory.getInstance("Ed25519").generatePublic(X509EncodedKeySpec(spki(raw)))
        val verifier = Signature.getInstance("Ed25519")
        verifier.initVerify(key)
        verifier.update(message)
        return verifier.verify(signature)
    }
}
