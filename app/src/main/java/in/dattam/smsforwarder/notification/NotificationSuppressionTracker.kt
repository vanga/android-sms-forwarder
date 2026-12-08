package `in`.dattam.smsforwarder.notification

import `in`.dattam.smsforwarder.data.ForwardingRule
import `in`.dattam.smsforwarder.matcher.SenderMatcher

data class PendingSuppression(
    val sender: String,
    val body: String,
    val recvTs: Long,
    val ruleId: Long,
    val ruleName: String,
    val recordedAt: Long = System.currentTimeMillis(),
)

data class SuppressionMatch(
    val sender: String,
    val bodyPreview: String,
    val ruleId: Long,
    val ruleName: String,
)

/**
 * Coordinates recently matched SMS messages (from SmsDispatchWorker) with
 * SmsNotificationListenerService so notifications are suppressed regardless of
 * whether the SMS app posts its notification before or after rule dispatch.
 */
object NotificationSuppressionTracker {
    private const val TTL_MS = 25_000L
    private const val MAX_PENDING = 50
    private const val PRE_WINDOW_MS = 5_000L
    private const val POST_WINDOW_MS = 25_000L

    private val lock = Any()
    private val pending = ArrayDeque<PendingSuppression>()

    @Volatile
    private var onPendingAdded: (() -> Unit)? = null

    fun setSweepCallback(callback: (() -> Unit)?) {
        onPendingAdded = callback
    }

    fun record(sender: String, body: String, recvTs: Long, rule: ForwardingRule) {
        val now = System.currentTimeMillis()
        synchronized(lock) {
            pruneLocked(now)
            pending.addLast(
                PendingSuppression(
                    sender = sender,
                    body = body,
                    recvTs = if (recvTs > 0L) recvTs else now,
                    ruleId = rule.id,
                    ruleName = rule.name,
                    recordedAt = now,
                )
            )
            while (pending.size > MAX_PENDING) pending.removeFirst()
        }
        onPendingAdded?.invoke()
    }

    /**
     * Attempts to match an incoming/active SMS notification against:
     * 1. Recently matched pending suppressions (covers SIM-scoped rules, contact-aliased
     *    senders, and Android 15+ redacted OTP notification bodies).
     * 2. Enabled suppressing rules with simSlot == 0 (fast path when the notification
     *    arrives before SmsDispatchWorker finishes).
     */
    fun matchNotification(
        postTime: Long,
        senderCandidates: List<String>,
        bodyCandidates: List<String>,
        suppressingRules: List<ForwardingRule>,
        now: Long = System.currentTimeMillis(),
    ): SuppressionMatch? {
        val cleanSenders = senderCandidates.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val cleanBodies = bodyCandidates.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val visibleBodies = cleanBodies.filterNot(::looksRedacted)
        val effectivePostTime = if (postTime > 0L) postTime else now

        val pendingSnapshot = synchronized(lock) {
            pruneLocked(now)
            pending.toList()
        }

        // 1. Check pending suppressions (most recent first).
        for (item in pendingSnapshot.asReversed()) {
            val delta = effectivePostTime - item.recvTs
            if (delta < -PRE_WINDOW_MS || delta > POST_WINDOW_MS) continue

            val senderHit = cleanSenders.any { sendersMatch(item.sender, it) }
            val bodyHit = visibleBodies.any { bodiesMatch(item.body, it) }

            // Sender match + either body match OR redacted/unavailable body.
            if (senderHit && (bodyHit || visibleBodies.isEmpty())) {
                return SuppressionMatch(
                    sender = item.sender,
                    bodyPreview = item.body.take(120),
                    ruleId = item.ruleId,
                    ruleName = item.ruleName,
                )
            }
            // Body match even when the SMS app displays a Contact name instead of the raw number.
            if (bodyHit) {
                return SuppressionMatch(
                    sender = item.sender,
                    bodyPreview = item.body.take(120),
                    ruleId = item.ruleId,
                    ruleName = item.ruleName,
                )
            }
        }

        // 2. Fast path: evaluate enabled sim-agnostic suppressing rules directly.
        if (cleanSenders.isEmpty()) return null
        val bestBody = visibleBodies.maxByOrNull { it.length }.orEmpty()
        for (rule in suppressingRules) {
            if (!rule.enabled || !rule.suppressNotification) continue
            // SIM-specific rules must wait for SmsDispatchWorker (which knows the SIM slot).
            if (rule.simSlot != 0) continue
            // If the rule filters on body text and the notification body is redacted/missing,
            // wait for SmsDispatchWorker to verify the real SMS body and trigger a sweep.
            if (!rule.bodyPattern.isNullOrBlank() && bestBody.isBlank()) continue

            val matchedSender = cleanSenders.firstOrNull { candidate ->
                SenderMatcher.matches(rule, candidate, bestBody)
            }
            if (matchedSender != null) {
                return SuppressionMatch(
                    sender = matchedSender,
                    bodyPreview = bestBody.take(120),
                    ruleId = rule.id,
                    ruleName = rule.name,
                )
            }
        }
        return null
    }

    internal fun sendersMatch(smsSender: String, notifSender: String): Boolean {
        val a = smsSender.trim()
        val b = notifSender.trim()
        if (a.isEmpty() || b.isEmpty()) return false
        if (a.equals(b, ignoreCase = true)) return true

        val digitsA = a.filter(Char::isDigit)
        val digitsB = b.filter(Char::isDigit)
        if (digitsA.length >= 10 && digitsB.length >= 10) {
            return digitsA.takeLast(10) == digitsB.takeLast(10)
        }
        return false
    }

    internal fun bodiesMatch(smsBody: String, notifBody: String): Boolean {
        val a = normalizeText(smsBody)
        val b = normalizeText(notifBody).trimEnd('.', '…').trim()
        if (a.isEmpty() || b.isEmpty()) return false
        if (a.equals(b, ignoreCase = true)) return true
        // Require a reasonable minimum snippet length to avoid accidental substring matches.
        if (b.length >= 6 && a.contains(b, ignoreCase = true)) return true
        if (a.length >= 6 && b.contains(a, ignoreCase = true)) return true
        return false
    }

    internal fun looksRedacted(text: String): Boolean {
        val lower = text.trim().lowercase()
        if (lower.isEmpty()) return true
        return lower == "sensitive notification content hidden" ||
            lower == "contents hidden" ||
            lower == "content hidden" ||
            lower == "new message" ||
            lower.contains("sensitive notification content hidden")
    }

    private fun normalizeText(text: String): String =
        text.trim().replace(Regex("\\s+"), " ")

    private fun pruneLocked(now: Long) {
        while (pending.isNotEmpty() && now - pending.first().recordedAt > TTL_MS) {
            pending.removeFirst()
        }
    }
}
