package com.example

import com.example.data.broker.PracticeCredentials
import com.example.data.broker.PracticeOrderRequest
import com.example.data.broker.UnavailablePracticeBrokerConnector
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigDecimal

class PracticeBrokerConnectorContractTest {
    @Test
    fun unavailableConnectorNeverClaimsAuthenticatedPracticeSession() = runBlocking {
        val connector = UnavailablePracticeBrokerConnector()
        val result = connector.connect(PracticeCredentials("test@example.invalid", charArrayOf('x')))
        assertFalse(result.authenticated)
        assertNull(result.sessionReference)
        assertFalse(connector.selectPracticeAccount().verified)
        assertFalse(connector.getBalance().available)
        assertFalse(connector.getInstrumentCatalog().available)
    }

    @Test
    fun unavailableConnectorNeverFabricatesBrokerOrderOrSettlement() = runBlocking {
        val connector = UnavailablePracticeBrokerConnector()
        val order = connector.submitOrder(
            PracticeOrderRequest(
                brokerInstrumentId = "EURUSD",
                direction = "CALL",
                amount = BigDecimal("1.00"),
                currency = "USD",
                expirySeconds = 60,
                idempotencyKey = "contract-test-stable-key"
            )
        )
        assertFalse(order.accepted)
        assertNull(order.brokerOrderId)
        assertEquals("UNAVAILABLE", order.status)

        val status = connector.getOrderStatus("not-a-real-broker-id")
        assertFalse(status.available)
        assertNull(status.brokerOrderId)
        assertNull(status.settlementOutcome)
        assertNull(status.brokerPnl)
    }
}
