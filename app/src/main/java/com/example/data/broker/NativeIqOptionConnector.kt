package com.example.data.broker

/**
 * Native broker boundary. Implementations must use authenticated broker responses;
 * local/synthetic values are never valid PRACTICE session evidence.
 *
 * Credentials and session material must never be persisted in Room or logged.
 */
class NativePracticeCredentials(
    internal val email: String,
    internal val password: CharArray
) {
    override fun toString(): String = "PracticeCredentials(email=<redacted>, password=<redacted>)"

    fun clear() {
        password.fill('\u0000')
    }
}

data class BrokerBalance(
    val amount: Double,
    val currencyCode: String
)

data class PracticeSessionEvidence(
    val authenticated: Boolean,
    val accountMode: String,
    val brokerAccountId: String,
    val balance: BrokerBalance,
    /** Must identify evidence obtained from the authenticated broker session. */
    val evidenceSource: String
)

data class NativeBrokerInstrument(
    val brokerInstrumentId: String,
    val displaySymbol: String,
    val isOpen: Boolean
)

data class NativeBrokerCandle(
    val timestampMillis: Long,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val volume: Double,
    val source: String
)

data class NativeBrokerOrderRequest(
    val brokerInstrumentId: String,
    val direction: String,
    val amountMinor: Long,
    val currencyCode: String,
    val expirySeconds: Int,
    val idempotencyKey: String
)

data class BrokerOrderAcceptance(
    val brokerOrderId: String,
    val acceptedAtMillis: Long,
    val evidenceSource: String
)

data class BrokerOrderSettlement(
    val brokerOrderId: String,
    val outcome: String,
    val stakeMinor: Long,
    val payoutMinor: Long,
    val netPnlMinor: Long,
    val currencyCode: String,
    val settledAtMillis: Long,
    val evidenceSource: String
)

/**
 * Contract only. No implementation is considered production-ready until it has
 * passed the PRACTICE acceptance suite against the broker.
 */
interface NativeIqOptionConnector {
    suspend fun connect(credentials: NativePracticeCredentials): PracticeSessionEvidence
    suspend fun selectPracticeAccount(): PracticeSessionEvidence
    suspend fun getSessionEvidence(): PracticeSessionEvidence
    suspend fun getInstruments(): List<NativeBrokerInstrument>
    suspend fun getCandles(
        brokerInstrumentId: String,
        timeframeSeconds: Int,
        count: Int
    ): List<NativeBrokerCandle>
    suspend fun submitPracticeOrder(request: NativeBrokerOrderRequest): BrokerOrderAcceptance
    suspend fun getOrderSettlement(brokerOrderId: String): BrokerOrderSettlement?
    suspend fun disconnect()
}

/**
 * Fail-closed validation shared by UI/domain layers. It intentionally rejects
 * missing, malformed, simulated, or non-PRACTICE account evidence.
 */
object PracticeSessionVerifier {
    private val currencyPattern = Regex("^[A-Z]{3}$")

    fun verify(evidence: PracticeSessionEvidence): Result<PracticeSessionEvidence> {
        if (!evidence.authenticated) {
            return Result.failure(IllegalStateException("Broker session is not authenticated"))
        }
        if (evidence.accountMode != "PRACTICE") {
            return Result.failure(IllegalStateException("Only a broker-confirmed PRACTICE account is allowed"))
        }
        if (evidence.brokerAccountId.isBlank()) {
            return Result.failure(IllegalStateException("Broker account identifier is missing"))
        }
        if (!evidence.balance.amount.isFinite() || evidence.balance.amount < 0.0) {
            return Result.failure(IllegalStateException("Broker balance is invalid"))
        }
        if (!currencyPattern.matches(evidence.balance.currencyCode)) {
            return Result.failure(IllegalStateException("Broker currency is invalid"))
        }
        if (evidence.evidenceSource != "AUTHENTICATED_BROKER_SESSION") {
            return Result.failure(IllegalStateException("Session evidence is not broker-authenticated"))
        }
        return Result.success(evidence)
    }
}
