package studio.sculk.licensing

internal class Receipt(val leaseReceived: Long, val leaseIat: Long, val highWater: Long)

internal sealed interface OfflineLease {
    val revokedKids: Set<String>

    class Allowed(val validUntil: Long, val highWater: Long, override val revokedKids: Set<String>) : OfflineLease

    class Denied(val lk: String, override val revokedKids: Set<String>) : OfflineLease

    companion object {
        private const val SLACK = 600L

        /** All local timestamps are Unix seconds. Only the lifetime comes from the signed clock. */
        fun decide(stored: ByteArray?, state: Receipt?, binding: Binding, context: VerificationContext): OfflineLease {
            if (stored == null) return Denied("LK-05", context.revokedKids)
            return decide(Envelope.open(stored, context), state, binding, context)
        }

        fun decide(opened: Opened, state: Receipt?, binding: Binding, context: VerificationContext): OfflineLease {
            fun deny(lk: String) = Denied(lk, opened.revokedKids)
            if (opened !is Opened.Verified) return deny("LK-08")
            val lease = opened.payload as? Payload.Lease ?: return deny("LK-08")
            val claims = opened.claims
            if (!lease.withinCaps(claims.iat)) return deny("LK-08")
            if (!claims.matches(binding) || !lease.covers(binding.major)) return deny("LK-07")
            if (state == null || state.leaseIat != claims.iat) return deny("LK-08")

            val now = context.now
            val lifetime = lease.notAfter - claims.iat
            val upper = try {
                Math.addExact(state.leaseReceived, lifetime + SLACK)
            } catch (_: ArithmeticException) {
                return deny("LK-08")
            }
            val latest = maxOf(state.highWater, state.leaseReceived)
            if (latest >= Long.MIN_VALUE + SLACK && now < latest - SLACK) return deny("LK-08")
            if (now > upper) return deny("LK-06")
            return Allowed(upper, maxOf(state.highWater, now), opened.revokedKids)
        }
    }
}
