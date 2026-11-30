package com.example.data.broker

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PracticeAccountControllerTest {
    private class FakeGateway(
        private val result: BrokerConnectionResult,
        private val session: BrokerSession?
    ) : PracticeBrokerGateway {
        var disconnected = false
        override suspend fun connect(email: String, password: CharArray) = result
        override suspend fun getSession() = session
        override suspend fun getInstruments() = emptyList<BrokerInstrument>()
        override suspend fun getCandles(brokerInstrumentId: String, timeframeSeconds: Int, count: Int) =
            emptyList<BrokerCandle>()
        override suspend fun submitOrder(request: BrokerOrderRequest) =
            BrokerOrderSubmission.Rejected("TEST_ONLY", "Not implemented in fake.")
        override suspend fun getOrderStatus(brokerOrderId: String) =
            BrokerOrderStatus.Unknown(brokerOrderId, "Test fake.")
        override suspend fun disconnect() { disconnected = true }
    }

    private fun session() = BrokerSession(
        accountMode = BrokerAccountMode.PRACTICE,
        accountId = "practice-123",
        currencyCode = "USD",
        balanceMinor = 1_000_000L,
        authenticatedAtMillis = System.currentTimeMillis() - 1_000L,
        sessionExpiresAtMillis = null
    )

    @Test
    fun connectedStateRequiresSessionReadbackAndPracticeValidation() = runBlocking {
        val verified = session()
        val gateway = FakeGateway(BrokerConnectionResult.Connected(verified), verified)
        val controller = PracticeAccountController(gateway)
        val password = "secret".toCharArray()
        val state = controller.connect("user@example.com", password, false)
        assertTrue(state is PracticeAccountState.Connected)
        assertTrue(password.all { it == '\u0000' })
    }

    @Test
    fun rejectsConnectionWhenBrokerReadbackIsMissing() = runBlocking {
        val gateway = FakeGateway(BrokerConnectionResult.Connected(session()), null)
        val controller = PracticeAccountController(gateway)
        val state = controller.connect("user@example.com", "secret".toCharArray(), false)
        assertTrue(state is PracticeAccountState.Failed)
        assertTrue(gateway.disconnected)
    }

    @Test
    fun rememberCredentialsOnlyWhenExplicitlyRequested() = runBlocking {
        val verified = session()
        var persistedPassword: String? = null
        var cleared = 0
        val gateway = FakeGateway(BrokerConnectionResult.Connected(verified), verified)
        val controller = PracticeAccountController(
            gateway,
            persistCredentials = { _, password -> persistedPassword = password },
            clearPersistedCredentials = { cleared++ }
        )
        controller.connect("user@example.com", "secret".toCharArray(), false)
        assertEquals(null, persistedPassword)
        assertEquals(1, cleared)

        controller.connect("user@example.com", "secret2".toCharArray(), true)
        assertEquals("secret2", persistedPassword)
    }

    @Test
    fun challengeDoesNotBecomeConnected() = runBlocking {
        val gateway = FakeGateway(
            BrokerConnectionResult.ChallengeRequired("OTP", "Enter verification code."),
            null
        )
        val controller = PracticeAccountController(gateway)
        val state = controller.connect("user@example.com", "secret".toCharArray(), false)
        assertTrue(state is PracticeAccountState.ChallengeRequired)
        assertFalse(state is PracticeAccountState.Connected)
        assertTrue(gateway.disconnected)
    }
    @Test
    fun validatesAuthenticationTimestampAfterBrokerConnectCompletes() = runBlocking {
        val verified = BrokerSession(
            accountMode = BrokerAccountMode.PRACTICE,
            accountId = "practice-123",
            currencyCode = "USD",
            balanceMinor = 1_000_000L,
            authenticatedAtMillis = 5_000L,
            sessionExpiresAtMillis = null
        )
        val gateway = FakeGateway(BrokerConnectionResult.Connected(verified), verified)
        val controller = PracticeAccountController(gateway)
        val state = controller.connect(
            "user@example.com",
            "secret".toCharArray(),
            false,
            nowMillis = { 6_000L }
        )
        assertTrue(state is PracticeAccountState.Connected)
    }

}
