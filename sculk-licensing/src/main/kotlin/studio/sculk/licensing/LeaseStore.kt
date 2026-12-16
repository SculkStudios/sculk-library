package studio.sculk.licensing

import kotlinx.coroutines.delay
import studio.sculk.io.DurableFiles
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Base64

internal class StoredLease(val bytes: ByteArray, val received: Long, val iat: Long)

internal data class LicenseState(
    val highWater: Long = Long.MIN_VALUE,
    val revoked: Set<String> = emptySet(),
    val refused: String? = null,
    val unknownRefusal: Boolean = false,
    val refusedKey: String? = null,
    val leaseNonce: String? = null,
    val answerIat: Long = Long.MIN_VALUE,
    val removedInstall: String? = null,
    val retiredKey: String? = null,
    val disclosed: Boolean = false,
    val noticeHashes: Set<String> = emptySet(),
) {
    fun interruptedAcceptance(claims: Claims): Boolean = claims.nonce != leaseNonce && claims.iat >= answerIat

    fun accepted(received: Long, claims: Claims): LicenseState = LicenseState(
        received,
        revoked,
        leaseNonce = claims.nonce,
        answerIat = claims.iat,
        disclosed = disclosed,
        noticeHashes = noticeHashes,
    )
}

internal class StoredDecision(val result: OfflineLease, val lease: StoredLease? = null, val answer: Opened.Verified? = null)

/** Per-handle state. Access is serialized with the request that produced each answer. */
internal class LeaseStore(folder: Path, private val write: ((Path, ByteArray?) -> Unit)? = null) {
    private val installFile = folder.resolve("license.install")
    private val leaseFile = folder.resolve("license.lease")
    private val stateFile = folder.resolve("license.state")
    var state = LicenseState()
        private set
    var writeProblem: String? = null
        private set
    val writeFailed: Boolean get() = writeProblem != null
    private val unreadable = mutableSetOf<Path>()
    private val records = mutableMapOf<Path, Map<String, String>>()
    val readProblem: String get() {
        val files = unreadable.joinToString(" and ") { it.fileName.toString() }
        return "Could not read $files. Check file permissions and close any program using these files, then restart the server."
    }
    val readFailed: Boolean get() = unreadable.isNotEmpty()
    private var runningNonce: String? = null
    private var owner: String? = null
    private var recoveredWithoutFile = false
    private var created = 0L

    private fun installId(): String? = try {
        read(installFile)?.get("id")?.takeIf { Envelope.decode(it)?.size == 16 }
    } catch (_: Exception) {
        null
    }

    private fun receiptOrNull(): StoredLease? = try {
        readLease()
    } catch (_: Exception) {
        null
    }

    suspend fun begin(nowMillis: Long, product: LicenseProduct): String? {
        state = readState()
        var previous = installId()
        var receipt = receiptOrNull()
        if (readFailed) {
            // Another program may briefly have the file open. Retry before choosing an identity.
            delay(25)
            state = readState()
            previous = installId()
            receipt = receiptOrNull()
        }
        created = records[installFile]?.get("created")?.toLongOrNull() ?: nowMillis
        remember(product.revokedKids)
        if (previous != null && previous != state.removedInstall) {
            owner = previous
            return previous
        }
        val recovered = receipt?.let { recoverInstall(it, product, nowMillis / 1000) }
        val id = recovered ?: newId()
        if (installFile !in unreadable) {
            val create = Files.notExists(installFile, LinkOption.NOFOLLOW_LINKS)
            val saved = save(installFile, "id=$id\ncreated=$nowMillis\n", create) {
                // Only replace a damaged or retired record if it is still the one we read.
                installId() == previous && installFile !in unreadable
            }
            if (saved) {
                owner = id
                return id
            }
            // The winning file was published whole. A concurrent creator must use that identity too.
            val winner = installId()
            if (winner != null && winner != state.removedInstall) {
                owner = winner
                return winner
            }
        }
        recoveredWithoutFile = recovered != null
        owner = recovered
        return recovered
    }

    private fun owns(id: String): Boolean {
        val current = installId()
        if (current != null) return current == id
        if (installFile in unreadable || !Files.notExists(installFile, LinkOption.NOFOLLOW_LINKS)) return recoveredWithoutFile

        // A running server can rebuild a deleted folder. Another handle may have released this ID
        // since startup, so consult the on-disk state at publication and never replace a winner.
        if (owner != id) return false
        val bytes = "format=1\nid=$id\ncreated=$created\n".encodeToByteArray()
        return publish(installFile, bytes, create = true) {
            readState().removedInstall != id && stateFile !in unreadable
        } && installId() == id
    }

    private suspend fun recoverInstall(receipt: StoredLease, product: LicenseProduct, now: Long): String? {
        val opened = Envelope.open(receipt.bytes, product.context(state.revoked, now))
        remember(opened.revokedKids)
        if (opened !is Opened.Verified) return null
        val lease = opened.payload as? Payload.Lease ?: return null
        val claims = opened.claims
        if (claims.product != product.id || receipt.iat != claims.iat || !lease.withinCaps(claims.iat)) return null
        if (state.removedInstall != null && claims.nonce == state.leaseNonce) return null
        return claims.installId.takeIf { it != state.removedInstall && Envelope.decode(it)?.size == 16 }
    }

    suspend fun disclosed() {
        persist(state.copy(disclosed = true))
    }

    suspend fun newNotices(notices: List<String>): List<String> {
        val seen = state.noticeHashes.toMutableSet()
        val fresh = notices.filter { text ->
            val digest = MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray())
            seen.add(Base64.getUrlEncoder().withoutPadding().encodeToString(digest))
        }
        if (fresh.isNotEmpty()) persist(state.copy(noticeHashes = seen.toList().takeLast(16384).toSet()))
        return fresh
    }

    suspend fun remember(kids: Set<String>) {
        if (!state.revoked.containsAll(kids)) persist(state.copy(revoked = state.revoked + kids))
    }

    // Only the lease file commits an acceptance. Never clear an old refusal on disk if the new receipt did not land.
    suspend fun accept(bytes: ByteArray, received: Long, answer: Opened.Verified): Boolean {
        val claims = answer.claims
        if (leaseFile in unreadable) receiptOrNull()
        runningNonce = claims.nonce
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        val receipt = "lease_received=$received\nlease_iat=${claims.iat}\nenvelope=$encoded\n"
        if (!save(leaseFile, receipt) { owns(claims.installId) }) {
            if (!writeFailed) writeProblem = "Could not save license.lease. Check whether another server uses this folder."
            remember(answer.revokedKids)
            return false
        }
        persist(state.accepted(received, claims).copy(revoked = answer.revokedKids))
        return true
    }

    // Record the nonce of the actual file, even if a previous renewal failed to write its state.
    suspend fun refuse(
        answer: Opened.Verified,
        code: LicenseCode,
        removed: Boolean,
        context: VerificationContext,
        alsoRefused: String? = null,
    ) {
        val claims = answer.claims
        val receipt = receiptOrNull()
        val previous = receipt?.let { (Envelope.open(it.bytes, context) as? Opened.Verified)?.claims }
        val current = installId()
        if (current != null && current != claims.installId) return
        val unrelated = previous != null && (previous.installId != claims.installId || previous.product != claims.product)
        // A partial restore can pair a removed ID with a newer receipt. Retire only the named ID.
        if (unrelated && !(removed && current == claims.installId)) return
        val retired = previous?.takeUnless(state::interruptedAcceptance)?.keyFp
            ?.takeIf { it == state.refusedKey || it == state.retiredKey } ?: alsoRefused
        persist(
            state.copy(
                revoked = answer.revokedKids,
                refused = (answer.payload as? Payload.Refusal)?.lk ?: code.lk,
                unknownRefusal = code == LicenseCode.UNKNOWN_REFUSAL,
                refusedKey = claims.keyFp,
                retiredKey = retired,
                leaseNonce = previous?.nonce ?: runningNonce ?: state.leaseNonce ?: "unknown",
                answerIat = claims.iat,
                removedInstall = claims.installId.takeIf { removed },
            ),
        ) {
            // A retry may now be looking at a different installation's receipt.
            removed || receiptOrNull()?.bytes.contentEquals(receipt?.bytes)
        }
        // Even if state failed, try to retire the obsolete receipt. Check again after each write or retry.
        if (!unrelated && previous != null && (previous.keyFp == claims.keyFp || previous.keyFp == alsoRefused)) {
            save(leaseFile, null) {
                receiptOrNull()?.bytes.contentEquals(receipt.bytes) && owns(claims.installId)
            }
        }
        if (removed) save(installFile, null) { installId() == claims.installId }
    }

    suspend fun offline(binding: Binding, context: VerificationContext): StoredDecision {
        fun deny(lk: String) = StoredDecision(OfflineLease.Denied(lk, state.revoked))
        val stored = try {
            readLease() ?: return deny("LK-05")
        } catch (_: Exception) {
            return deny("LK-08")
        }
        val answer = Envelope.open(stored.bytes, context)
        remember(answer.revokedKids)
        if (answer !is Opened.Verified) return deny("LK-08")
        val claims = answer.claims
        val lease = answer.payload as? Payload.Lease ?: return deny("LK-08")
        if (!lease.withinCaps(claims.iat)) return deny("LK-08")
        if (!claims.matches(binding) || !lease.covers(binding.major)) return deny("LK-07")
        if (claims.iat != stored.iat) return deny("LK-08")

        // A crash after replacing the receipt leaves the old nonce in state. An older backup cannot undo a refusal.
        if (state.interruptedAcceptance(claims)) {
            persist(state.accepted(stored.received, claims))
        }
        if (state.refusedKey == binding.keyFp || state.retiredKey == binding.keyFp) return deny("LK-05")
        val receipt = Receipt(stored.received, stored.iat, state.highWater)
        val result = OfflineLease.decide(answer, receipt, binding, context)
        if (result is OfflineLease.Allowed) {
            runningNonce = claims.nonce
            if (result.highWater != state.highWater) persist(state.copy(highWater = result.highWater))
        }
        return StoredDecision(result, stored, answer)
    }

    private suspend fun persist(next: LicenseState, stillCurrent: () -> Boolean = { true }) {
        state = next
        save(
            stateFile,
            "high_water=${next.highWater}\nrevoked_kids=${next.revoked.sorted().joinToString(",")}\n" +
                "refused=${next.refused.orEmpty()}\nrefused_key=${next.refusedKey.orEmpty()}\n" +
                "unknown_refusal=${next.unknownRefusal}\n" +
                "lease_nonce=${next.leaseNonce.orEmpty()}\nanswer_iat=${next.answerIat}\n" +
                "removed_install=${next.removedInstall.orEmpty()}\nretired_key=${next.retiredKey.orEmpty()}\n" +
                "disclosed=${next.disclosed}\nnotices=${next.noticeHashes.joinToString(",")}\n",
        ) { stillCurrent() && owner?.let(::owns) != false }
    }

    private fun readState(): LicenseState = try {
        val map = read(stateFile).orEmpty()
        LicenseState(
            map["high_water"]?.toLongOrNull() ?: Long.MIN_VALUE,
            map["revoked_kids"].orEmpty().split(',').filter { Regex("(prod|test)-[a-z0-9-]{1,48}").matches(it) }.toSet(),
            map["refused"]?.takeIf { Regex("LK-[0-9]{2}").matches(it) },
            map["unknown_refusal"] == "true",
            map["refused_key"]?.takeIf { Regex("[a-f0-9]{12}").matches(it) },
            map["lease_nonce"]?.takeIf { it == "unknown" || Envelope.decode(it)?.size == 16 },
            map["answer_iat"]?.toLongOrNull() ?: Long.MIN_VALUE,
            map["removed_install"]?.takeIf { Envelope.decode(it)?.size == 16 },
            map["retired_key"]?.takeIf { Regex("[a-f0-9]{12}").matches(it) },
            map["disclosed"] == "true",
            map["notices"].orEmpty().split(',').filter { it.length == 43 && Envelope.decode(it)?.size == 32 }.toSet(),
        )
    } catch (_: Exception) {
        LicenseState()
    }

    private fun readLease(): StoredLease? {
        val map = read(leaseFile) ?: return null
        return StoredLease(
            requireNotNull(Envelope.decode(map.getValue("envelope"))),
            map.getValue("lease_received").toLong(),
            map.getValue("lease_iat").toLong(),
        )
    }

    private fun read(path: Path): Map<String, String>? {
        val limit = if (path == stateFile) 1024 * 1024 else 65536
        val bytes = try {
            Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS).use { it.readNBytes(limit + 1) }
        } catch (_: NoSuchFileException) {
            unreadable.remove(path)
            records.remove(path)
            return null
        } catch (failure: IOException) {
            unreadable.add(path)
            throw failure
        } catch (failure: SecurityException) {
            unreadable.add(path)
            throw failure
        }
        unreadable.remove(path)
        records.remove(path)
        require(bytes.size <= limit)
        val fields = mutableMapOf<String, String>()
        bytes.decodeToString(throwOnInvalidSequence = true).lineSequence().filter(String::isNotEmpty).forEach {
            require('=' in it && fields.put(it.substringBefore('='), it.substringAfter('=')) == null)
        }
        require(fields["format"] == "1")
        records[path] = fields
        return fields
    }

    fun resetWriteFailure() {
        writeProblem = null
    }

    private suspend fun save(path: Path, text: String?, create: Boolean = false, owned: () -> Boolean = { true }): Boolean {
        if (path in unreadable && (path != leaseFile || text == null)) return false
        val bytes = text?.let {
            val keys = it.lineSequence().map { line -> line.substringBefore('=') }.toSet()
            buildString {
                append("format=1\n").append(it)
                for ((name, value) in records[path].orEmpty()) {
                    if (name != "format" && name !in keys) append("$name=$value\n")
                }
            }.encodeToByteArray()
        }
        fun checked(): Boolean {
            val matches = owned()
            if (!matches && installFile in unreadable) throw FileSystemException(installFile.toString())
            return matches
        }
        for (pause in retryDelays) {
            if (pause > 0) delay(pause)
            try {
                if (write == null) {
                    if (!publish(path, bytes, create, ::checked)) return false
                } else {
                    if (!checked()) return false
                    write(path, bytes)
                }
                unreadable.remove(path)
                if (text == null) records.remove(path)
                return true
            } catch (failure: IOException) {
                val cause = failure.cause ?: failure
                if (create && cause is FileAlreadyExistsException) return false
                if (cause !is FileSystemException) break
            } catch (_: SecurityException) {
                break
            } catch (_: UnsupportedOperationException) {
                break
            }
        }
        val action = if (text == null) "remove" else "save"
        if (writeProblem == null) {
            writeProblem = "Could not $action ${path.fileName}. Check folder permissions and close any program using the file."
        }
        return false
    }
}

private val retryDelays = longArrayOf(0, 20, 50, 100, 200)

internal fun replaceFile(path: Path, bytes: ByteArray?) {
    publish(path, bytes, false) { true }
}

private fun publish(path: Path, bytes: ByteArray?, create: Boolean, owned: () -> Boolean): Boolean {
    if (bytes == null) {
        if (!owned()) return false
        Files.deleteIfExists(path)
        return true
    }
    var moved = false
    DurableFiles.replace(path, bytes, DurableFiles.OWNER_ONLY) { from, to ->
        if (!owned()) return@replace
        try {
            if (create) publishFirst(from, to) else DurableFiles.moveAtomically(from, to)
            moved = true
        } catch (failure: FileSystemException) {
            // A receipt must never fall back to an in-place write on a single-file bind mount.
            throw IOException("Cannot replace licence file atomically.", failure)
        }
    }
    return moved
}

private fun publishFirst(from: Path, to: Path) {
    // ATOMIC_MOVE can replace a winner even without REPLACE_EXISTING. A link publishes the complete
    // file exclusively. DurableFiles removes the temporary name. Use a non-replacing move on other stores.
    try {
        Files.createLink(to, from)
    } catch (exists: FileAlreadyExistsException) {
        throw exists
    } catch (_: UnsupportedOperationException) {
        Files.move(from, to)
    } catch (_: IOException) {
        Files.move(from, to)
    }
}
