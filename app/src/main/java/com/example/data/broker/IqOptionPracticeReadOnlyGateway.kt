package com.example.data.broker

import kotlinx.coroutines.CancellationException
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Currency

/**
 * Read-only native PRACTICE gateway.
 *
 * Completes HTTPS login -> secure WebSocket -> SSID/timeSync/profile
 * -> PRACTICE type-4 balance lookup. Instrument discovery, candle retrieval and all
 * order methods remain deliberately disabled until their response schemas are validated.
 */
class IqOptionPracticeReadOnlyGateway(
    private val loginClient: IqOptionHttpLoginClient = IqOptionHttpLoginClient(),
    private val transportFactory: () -> IqOptionWebSocketTransport = {
        IqOptionWebSocketTransport()
    },
    private val nowMillis: () -> Long = System::currentTimeMillis
) : PracticeBrokerGateway {

    @Volatile
    private var transport: IqOptionWebSocketTransport? = null

    @Volatile
    private var verifiedSession: BrokerSession? = null

    @Volatile
    private var practiceBalanceId: String? = null

    override suspend fun connect(
        email: String,
        password: CharArray
    ): BrokerConnectionResult {
        disconnect()

        return try {
            when (val login = loginClient.login(email, password)) {
                is IqOptionHttpLoginClient.Result.Rejected -> {
                    BrokerConnectionResult.Failed(
                        reasonCode = login.reasonCode,
                        message = "IQ Option HTTPS authentication was rejected (HTTP " + login.httpStatus + ")."
                    )
                }

                IqOptionHttpLoginClient.Result.ChallengeOrUnsupportedFlow -> {
                    BrokerConnectionResult.ChallengeRequired(
                        challengeType = "UNSUPPORTED_OR_MFA",
                        message = "The login endpoint did not return a secure SSID cookie. Additional verification may be required; this flow is not implemented."
                    )
                }

                is IqOptionHttpLoginClient.Result.Authenticated -> {
                    connectAuthenticated(login.ssid)
                }
            }
        } catch (cancelled: CancellationException) {
            disconnect()
            throw cancelled
        } catch (_: Exception) {
            disconnect()
            BrokerConnectionResult.Failed(
                reasonCode = "PRACTICE_SESSION_SETUP_FAILED",
                message = "Could not establish and verify an IQ Option PRACTICE session."
            )
        }
    }

    private suspend fun connectAuthenticated(ssid: String): BrokerConnectionResult {
        val socket = transportFactory()
        transport = socket
        socket.open()

        val protocol = IqOptionReadOnlySessionProtocol(socket)
        val profile = protocol.authenticateSession(ssid)
        val practiceBalance = profile.requireSinglePracticeBalance()

        val balances = protocol.requestBalances()
        val matchingBalances = balances.filter { it.balanceId == practiceBalance.balanceId }
        require(matchingBalances.size == 1) {
            "Broker balance response did not contain exactly one verified PRACTICE balance."
        }

        val balance = matchingBalances.single()
        val userId = profile.userId?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("Broker profile user ID is missing.")
        val balanceMinor = toMinorUnits(balance.amount, balance.currencyCode)

        val session = BrokerSession(
            accountMode = BrokerAccountMode.PRACTICE,
            accountId = userId,
            currencyCode = balance.currencyCode,
            balanceMinor = balanceMinor,
            authenticatedAtMillis = nowMillis(),
            sessionExpiresAtMillis = null
        )
        require(PracticeSessionGate.validate(session, nowMillis())) {
            "PRACTICE session failed local validation."
        }

        practiceBalanceId = practiceBalance.balanceId
        verifiedSession = session
        return BrokerConnectionResult.Connected(session)
    }

    override suspend fun getSession(): BrokerSession? {
        val activeTransport = transport ?: return null
        if (activeTransport.state != IqOptionWebSocketTransport.State.OPEN) {
            verifiedSession = null
            practiceBalanceId = null
            return null
        }
        return verifiedSession
    }

    override suspend fun getInstruments(): List<BrokerInstrument> = emptyList()

    override suspend fun getCandles(
        brokerInstrumentId: String,
        timeframeSeconds: Int,
        count: Int
    ): List<BrokerCandle> = emptyList()

    override suspend fun submitOrder(request: BrokerOrderRequest): BrokerOrderSubmission =
        BrokerOrderSubmission.Rejected(
            reasonCode = "READ_ONLY_CONNECTOR",
            message = "PRACTICE order submission is disabled in the read-only connector milestone."
        )

    override suspend fun getOrderStatus(brokerOrderId: String): BrokerOrderStatus =
        BrokerOrderStatus.Unknown(
            brokerOrderId = brokerOrderId,
            reason = "Order status is unavailable because execution is disabled."
        )

    override suspend fun disconnect() {
        verifiedSession = null
        practiceBalanceId = null
        transport?.close()
        transport = null
    }

    companion object {
        /**
         * Convert the broker's major-unit decimal amount into the ISO currency's
         * minor-unit integer representation used by BrokerSession and the local ledger.
         */
        internal fun toMinorUnits(amount: Double, currencyCode: String): Long {
            require(amount.isFinite() && amount >= 0.0) { "Broker amount is invalid." }
            require(currencyCode.matches(Regex("[A-Z]{3}"))) { "Currency code is invalid." }
            val fractionDigits = Currency.getInstance(currencyCode).defaultFractionDigits
            require(fractionDigits >= 0) { "Currency fraction digits are undefined." }
            return BigDecimal(amount.toString())
                .setScale(fractionDigits, RoundingMode.UNNECESSARY)
                .movePointRight(fractionDigits)
                .longValueExact()
        }
    }
}
