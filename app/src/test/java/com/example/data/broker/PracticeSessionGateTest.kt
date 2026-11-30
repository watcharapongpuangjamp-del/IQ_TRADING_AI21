package com.example.data.broker

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PracticeSessionGateTest {
    private fun validSession(
        mode: BrokerAccountMode = BrokerAccountMode.PRACTICE,
        balanceMinor: Long = 1_000_000L,
        currency: String = "USD",
        expiresAt: Long? = null
    ) = BrokerSession(
        accountMode = mode,
        accountId = "practice-account-test",
        currencyCode = currency,
        balanceMinor = balanceMinor,
        authenticatedAtMillis = System.currentTimeMillis() - 1_000L,
        sessionExpiresAtMillis = expiresAt
    )

    @Test
    fun acceptsOnlyWellFormedUnexpiredPracticeSession() {
        assertTrue(PracticeSessionGate.validate(validSession(), System.currentTimeMillis()))
        assertFalse(PracticeSessionGate.validate(validSession(currency = "US"), System.currentTimeMillis()))
        assertFalse(
            PracticeSessionGate.validate(
                validSession(expiresAt = System.currentTimeMillis() - 1L),
                System.currentTimeMillis()
            )
        )
        assertFalse(
            PracticeSessionGate.validate(
                validSession(balanceMinor = -1L),
                System.currentTimeMillis()
            )
        )
    }

    @Test
    fun rejectsOrderWhenCurrencyOrBalanceDoesNotMatchSession() {
        val session = validSession(balanceMinor = 5_000L)
        val base = BrokerOrderRequest(
            brokerInstrumentId = "EURUSD",
            direction = "CALL",
            amountMinor = 1_000L,
            currencyCode = "USD",
            expirySeconds = 60,
            idempotencyKey = "stable-test-key"
        )
        assertTrue(PracticeSessionGate.validateOrder(base, session))
        assertFalse(PracticeSessionGate.validateOrder(base.copy(currencyCode = "THB"), session))
        assertFalse(PracticeSessionGate.validateOrder(base.copy(amountMinor = 6_000L), session))
        assertFalse(PracticeSessionGate.validateOrder(base.copy(direction = "BUY"), session))
        assertFalse(PracticeSessionGate.validateOrder(base.copy(idempotencyKey = ""), session))
    }

    @Test
    fun unavailableGatewayNeverClaimsConnectionOrAcceptsOrders() = kotlinx.coroutines.runBlocking {
        val gateway = UnavailablePracticeBrokerGateway()
        val result = gateway.connect("test@example.com", charArrayOf('x'))
        assertTrue(result is BrokerConnectionResult.Failed)
        assertTrue(gateway.getSession() == null)
        val order = gateway.submitOrder(
            BrokerOrderRequest("EURUSD", "CALL", 100L, "USD", 60, "stable-key")
        )
        assertTrue(order is BrokerOrderSubmission.Rejected)
    }
}
