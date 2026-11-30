package com.example

import com.example.data.broker.BrokerBalance
import com.example.data.broker.PracticeSessionEvidence
import com.example.data.broker.PracticeSessionVerifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PracticeSessionVerifierTest {
    private fun validEvidence() = PracticeSessionEvidence(
        authenticated = true,
        accountMode = "PRACTICE",
        brokerAccountId = "practice-account-123",
        balance = BrokerBalance(10000.0, "USD"),
        evidenceSource = "AUTHENTICATED_BROKER_SESSION"
    )

    @Test
    fun acceptsOnlyCompleteAuthenticatedPracticeEvidence() {
        val result = PracticeSessionVerifier.verify(validEvidence())
        assertTrue(result.isSuccess)
        assertEquals("PRACTICE", result.getOrThrow().accountMode)
        assertEquals("USD", result.getOrThrow().balance.currencyCode)
    }

    @Test
    fun rejectsUnauthenticatedSession() {
        val result = PracticeSessionVerifier.verify(validEvidence().copy(authenticated = false))
        assertFalse(result.isSuccess)
    }

    @Test
    fun rejectsRealAndUnknownAccountModes() {
        assertFalse(PracticeSessionVerifier.verify(validEvidence().copy(accountMode = "REAL")).isSuccess)
        assertFalse(PracticeSessionVerifier.verify(validEvidence().copy(accountMode = "UNKNOWN")).isSuccess)
    }

    @Test
    fun rejectsSyntheticEvidence() {
        assertFalse(
            PracticeSessionVerifier.verify(validEvidence().copy(evidenceSource = "LOCAL_SIMULATION")).isSuccess
        )
    }

    @Test
    fun rejectsInvalidBalanceAndCurrency() {
        assertFalse(PracticeSessionVerifier.verify(validEvidence().copy(balance = BrokerBalance(-1.0, "USD"))).isSuccess)
        assertFalse(PracticeSessionVerifier.verify(validEvidence().copy(balance = BrokerBalance(Double.NaN, "USD"))).isSuccess)
        assertFalse(PracticeSessionVerifier.verify(validEvidence().copy(balance = BrokerBalance(100.0, "US"))).isSuccess)
    }

    @Test
    fun rejectsMissingBrokerAccountId() {
        assertFalse(PracticeSessionVerifier.verify(validEvidence().copy(brokerAccountId = " ")).isSuccess)
    }
}
