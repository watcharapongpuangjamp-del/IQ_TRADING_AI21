package com.example.data.broker

import java.math.BigDecimal

/**
 * Narrow boundary for the experimental IQ Option PRACTICE adapter.
 *
 * Implementations must use the authenticated broker session and broker-originated
 * responses. Local simulations must never implement this interface.
 */
interface PracticeBrokerConnector {
    suspend fun connect(credentials: PracticeCredentials): PracticeConnectionResult
    suspend fun selectPracticeAccount(): PracticeAccountResult
    suspend fun getBalance(): PracticeBalanceResult
    suspend fun getInstrumentCatalog(): PracticeInstrumentCatalogResult
    suspend fun getCandles(instrumentId: String, timeframeSeconds: Int, count: Int): PracticeCandlesResult
    suspend fun submitOrder(request: PracticeOrderRequest): PracticeOrderResult
    suspend fun getOrderStatus(brokerOrderId: String): PracticeOrderStatusResult
    suspend fun disconnect()
}

data class PracticeCredentials(val email: String, val password: CharArray)

data class PracticeConnectionResult(
    val authenticated: Boolean,
    val challengeRequired: Boolean,
    val sessionReference: String?,
    val message: String
)

data class PracticeAccountResult(
    val verified: Boolean,
    val accountType: String?,
    val accountId: String?,
    val message: String
)

data class PracticeBalanceResult(
    val available: Boolean,
    val amount: BigDecimal?,
    val currency: String?,
    val observedAtMillis: Long?,
    val message: String
)

data class PracticeInstrument(
    val brokerId: String,
    val displaySymbol: String,
    val isOpen: Boolean,
    val payoutRate: BigDecimal?
)

data class PracticeInstrumentCatalogResult(
    val available: Boolean,
    val instruments: List<PracticeInstrument>,
    val observedAtMillis: Long?,
    val message: String
)

data class PracticeCandle(
    val timestampMillis: Long,
    val open: BigDecimal,
    val high: BigDecimal,
    val low: BigDecimal,
    val close: BigDecimal,
    val volume: BigDecimal?
)

data class PracticeCandlesResult(
    val available: Boolean,
    val candles: List<PracticeCandle>,
    val sourceTimestampMillis: Long?,
    val message: String
)

data class PracticeOrderRequest(
    val brokerInstrumentId: String,
    val direction: String,
    val amount: BigDecimal,
    val currency: String,
    val expirySeconds: Int,
    val idempotencyKey: String
)

data class PracticeOrderResult(
    val accepted: Boolean,
    val brokerOrderId: String?,
    val status: String,
    val message: String
)

data class PracticeOrderStatusResult(
    val available: Boolean,
    val brokerOrderId: String?,
    val status: String,
    val settlementOutcome: String?,
    val brokerPnl: BigDecimal?,
    val currency: String?,
    val message: String
)

/**
 * Safe default until an authenticated, TLS-verified native protocol adapter
 * passes the PRACTICE contract tests. It deliberately performs no network IO.
 */
class UnavailablePracticeBrokerConnector : PracticeBrokerConnector {
    override suspend fun connect(credentials: PracticeCredentials) =
        PracticeConnectionResult(false, false, null, NOT_IMPLEMENTED)

    override suspend fun selectPracticeAccount() =
        PracticeAccountResult(false, null, null, NOT_IMPLEMENTED)

    override suspend fun getBalance() =
        PracticeBalanceResult(false, null, null, null, NOT_IMPLEMENTED)

    override suspend fun getInstrumentCatalog() =
        PracticeInstrumentCatalogResult(false, emptyList(), null, NOT_IMPLEMENTED)

    override suspend fun getCandles(instrumentId: String, timeframeSeconds: Int, count: Int) =
        PracticeCandlesResult(false, emptyList(), null, NOT_IMPLEMENTED)

    override suspend fun submitOrder(request: PracticeOrderRequest) =
        PracticeOrderResult(false, null, "UNAVAILABLE", NOT_IMPLEMENTED)

    override suspend fun getOrderStatus(brokerOrderId: String) =
        PracticeOrderStatusResult(false, null, "UNAVAILABLE", null, null, null, NOT_IMPLEMENTED)

    override suspend fun disconnect() = Unit

    private companion object {
        const val NOT_IMPLEMENTED =
            "Native IQ Option PRACTICE protocol adapter is not implemented or verified."
    }
}
