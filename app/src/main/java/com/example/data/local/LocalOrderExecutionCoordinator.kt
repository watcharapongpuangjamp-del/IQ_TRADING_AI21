package com.example.data.local

import java.util.UUID

/**
 * Local durability boundary for order execution.
 *
 * The caller must invoke createIntent() and receive true before any broker network call.
 * This class deliberately has no broker/network dependency.
 */
class LocalOrderExecutionCoordinator(
    private val ledger: LocalOrderLedgerDao,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() }
) {
    suspend fun createIntent(
        accountMode: String,
        instrument: String,
        timeframe: String,
        direction: String,
        amountMinor: Long,
        currencyCode: String,
        expirySeconds: Int,
        strategyId: String,
        requestFingerprint: String,
        idempotencyKey: String
    ): LocalOrderIntentEntity? {
        require(accountMode == "SIMULATION" || accountMode == "PRACTICE") {
            "Unsupported account mode: REAL execution is locked"
        }
        require(amountMinor > 0) { "Order amount must be positive" }
        require(currencyCode.matches(Regex("[A-Z]{3}"))) { "Currency must be an ISO-style 3-letter code" }
        require(expirySeconds > 0) { "Expiry must be positive" }
        require(instrument.isNotBlank() && strategyId.isNotBlank()) { "Instrument and strategy are required" }
        require(requestFingerprint.isNotBlank()) { "Request fingerprint is required" }
        require(idempotencyKey.isNotBlank()) { "Stable idempotency key is required" }

        val now = nowMillis()
        val localOrderId = newId()
        val intent = LocalOrderIntentEntity(
            localOrderId = localOrderId,
            idempotencyKey = idempotencyKey,
            accountMode = accountMode,
            instrument = instrument,
            timeframe = timeframe,
            direction = direction,
            amountMinor = amountMinor,
            currencyCode = currencyCode,
            expirySeconds = expirySeconds,
            strategyId = strategyId,
            requestFingerprint = requestFingerprint,
            status = "INTENT_CREATED",
            createdAtMillis = now,
            updatedAtMillis = now
        )
        val event = lifecycleEvent(
            localOrderId = localOrderId,
            type = "INTENT_CREATED",
            from = null,
            to = "INTENT_CREATED",
            source = "LOCAL",
            evidence = "LOCAL_OBSERVED",
            detail = "Durable intent created before broker submission",
            at = now
        )
        return if (ledger.createIntentWithEvent(intent, event)) intent else null
    }

    suspend fun markSubmissionSent(localOrderId: String): Boolean {
        val now = nowMillis()
        return ledger.transitionWithEvent(
            localOrderId = localOrderId,
            expectedStatuses = listOf("INTENT_CREATED"),
            newStatus = "SUBMISSION_SENT",
            updatedAtMillis = now,
            event = lifecycleEvent(
                localOrderId, "SUBMISSION_SENT", "INTENT_CREATED", "SUBMISSION_SENT",
                "LOCAL", "LOCAL_OBSERVED", "Submission attempt started", now
            )
        )
    }

    /** Use only when transport outcome is uncertain. This does not schedule or retry a request. */
    suspend fun markSubmissionUnknown(localOrderId: String, reason: String): Boolean {
        val now = nowMillis()
        return ledger.markUnknownWithEvent(
            localOrderId = localOrderId,
            updatedAtMillis = now,
            event = lifecycleEvent(
                localOrderId, "UNKNOWN", "SUBMISSION_SENT", "UNKNOWN",
                "LOCAL_TRANSPORT", "LOCAL_OBSERVED", reason, now
            )
        )
    }

    /** Recover in-flight submissions after process death; never sends a broker request. */
    suspend fun recoverInterruptedSubmissions(): Int =
        ledger.recoverInterruptedSubmissions(nowMillis())

    suspend fun recordBrokerAccepted(localOrderId: String, brokerOrderId: String): Boolean {
        require(brokerOrderId.isNotBlank()) { "Broker order ID is required" }
        val now = nowMillis()
        return ledger.attachBrokerOrderWithEvent(
            localOrderId = localOrderId,
            brokerOrderId = brokerOrderId,
            expectedStatuses = listOf("SUBMISSION_SENT"),
            status = "BROKER_ACCEPTED",
            updatedAtMillis = now,
            event = lifecycleEvent(
                localOrderId, "BROKER_ACCEPTED", "SUBMISSION_SENT", "BROKER_ACCEPTED",
                "BROKER", "BROKER_CONFIRMED", "Broker order ID: $brokerOrderId", now
            )
        )
    }

    private fun lifecycleEvent(
        localOrderId: String,
        type: String,
        from: String?,
        to: String,
        source: String,
        evidence: String,
        detail: String,
        at: Long
    ) = LocalOrderLifecycleEventEntity(
        eventId = newId(),
        localOrderId = localOrderId,
        eventType = type,
        fromState = from,
        toState = to,
        source = source,
        evidenceLevel = evidence,
        detail = detail,
        occurredAtMillis = at
    )
}
