package com.example.data.broker

/**
 * Native PRACTICE broker boundary.
 *
 * Implementations must use the authenticated broker session and broker-originated
 * evidence. They must never synthesize account balances, candles, order IDs or settlements.
 * REAL is intentionally not representable as an allowed account mode.
 */
enum class BrokerAccountMode {
    PRACTICE
}

data class BrokerSession(
    val accountMode: BrokerAccountMode,
    val accountId: String,
    val currencyCode: String,
    val balanceMinor: Long,
    val authenticatedAtMillis: Long,
    val sessionExpiresAtMillis: Long?
)

data class BrokerInstrument(
    val brokerInstrumentId: String,
    val displaySymbol: String,
    val isTradable: Boolean
)

data class BrokerCandle(
    val timestampMillis: Long,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val volume: Double?,
    val source: String
)

data class BrokerOrderRequest(
    val brokerInstrumentId: String,
    val direction: String,
    val amountMinor: Long,
    val currencyCode: String,
    val expirySeconds: Int,
    val idempotencyKey: String
)

sealed interface BrokerOrderStatus {
    data class Pending(val brokerOrderId: String, val observedAtMillis: Long) : BrokerOrderStatus
    data class Settled(
        val brokerOrderId: String,
        val outcome: String,
        val stakeMinor: Long,
        val payoutMinor: Long,
        val netPnlMinor: Long,
        val currencyCode: String,
        val settledAtMillis: Long,
        val evidenceReference: String
    ) : BrokerOrderStatus
    data class Rejected(val brokerOrderId: String, val reason: String) : BrokerOrderStatus
    data class Unknown(val brokerOrderId: String, val reason: String) : BrokerOrderStatus
}

sealed interface BrokerOrderSubmission {
    data class Accepted(
        val brokerOrderId: String,
        val acceptedAtMillis: Long,
        val evidenceReference: String
    ) : BrokerOrderSubmission

    data class Rejected(
        val reasonCode: String,
        val message: String
    ) : BrokerOrderSubmission

    /** A timeout/ambiguous response. Caller must persist UNKNOWN and reconcile; never retry blindly. */
    data class Unknown(
        val reason: String
    ) : BrokerOrderSubmission
}

sealed interface BrokerConnectionResult {
    data class Connected(val session: BrokerSession) : BrokerConnectionResult
    data class ChallengeRequired(val challengeType: String, val message: String) : BrokerConnectionResult
    data class Failed(val reasonCode: String, val message: String) : BrokerConnectionResult
}

/**
 * Interface only. A production implementation must not be wired until protocol,
 * TLS, account-mode verification, and broker-originated evidence tests pass.
 */
interface PracticeBrokerGateway {
    suspend fun connect(email: String, password: CharArray): BrokerConnectionResult
    suspend fun getSession(): BrokerSession?
    suspend fun getInstruments(): List<BrokerInstrument>
    suspend fun getCandles(
        brokerInstrumentId: String,
        timeframeSeconds: Int,
        count: Int
    ): List<BrokerCandle>
    suspend fun submitOrder(request: BrokerOrderRequest): BrokerOrderSubmission
    suspend fun getOrderStatus(brokerOrderId: String): BrokerOrderStatus
    suspend fun disconnect()
}

/**
 * Default implementation intentionally refuses to claim broker connectivity.
 * This keeps the app safe while the unofficial protocol adapter is being validated.
 */
class UnavailablePracticeBrokerGateway : PracticeBrokerGateway {
    override suspend fun connect(email: String, password: CharArray): BrokerConnectionResult =
        BrokerConnectionResult.Failed(
            reasonCode = "NATIVE_CONNECTOR_NOT_IMPLEMENTED",
            message = "Native IQ Option PRACTICE connector is not implemented or verified."
        )

    override suspend fun getSession(): BrokerSession? = null

    override suspend fun getInstruments(): List<BrokerInstrument> = emptyList()

    override suspend fun getCandles(
        brokerInstrumentId: String,
        timeframeSeconds: Int,
        count: Int
    ): List<BrokerCandle> = emptyList()

    override suspend fun submitOrder(request: BrokerOrderRequest): BrokerOrderSubmission =
        BrokerOrderSubmission.Rejected(
            reasonCode = "NATIVE_CONNECTOR_NOT_IMPLEMENTED",
            message = "Order submission is disabled until a verified PRACTICE session exists."
        )

    override suspend fun getOrderStatus(brokerOrderId: String): BrokerOrderStatus =
        BrokerOrderStatus.Unknown(
            brokerOrderId = brokerOrderId,
            reason = "Native connector is unavailable; no broker status can be verified."
        )

    override suspend fun disconnect() = Unit
}

/** Fail-closed validation applied to every account session before exposing it to the app. */
object PracticeSessionGate {
    fun validate(session: BrokerSession, nowMillis: Long): Boolean {
        if (session.accountMode != BrokerAccountMode.PRACTICE) return false
        if (session.accountId.isBlank()) return false
        if (!session.currencyCode.matches(Regex("[A-Z]{3}"))) return false
        if (session.balanceMinor < 0L) return false
        if (session.authenticatedAtMillis <= 0L || session.authenticatedAtMillis > nowMillis) return false
        if (session.sessionExpiresAtMillis != null && session.sessionExpiresAtMillis <= nowMillis) return false
        return true
    }

    fun validateOrder(request: BrokerOrderRequest, session: BrokerSession): Boolean {
        if (!validate(session, System.currentTimeMillis())) return false
        if (request.brokerInstrumentId.isBlank()) return false
        if (request.direction !in setOf("CALL", "PUT")) return false
        if (request.amountMinor <= 0L || request.amountMinor > session.balanceMinor) return false
        if (request.currencyCode != session.currencyCode) return false
        if (request.expirySeconds <= 0) return false
        if (request.idempotencyKey.isBlank()) return false
        return true
    }
}
