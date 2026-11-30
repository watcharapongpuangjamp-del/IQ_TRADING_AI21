package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.LocalOrderIntentEntity
import com.example.data.local.LocalOrderLedgerDao
import com.example.data.local.LocalOrderExecutionCoordinator
import com.example.data.local.LocalOrderLifecycleEventEntity
import com.example.data.local.LocalSettlementEvidenceEntity
import com.example.data.local.TradingDatabase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LocalOrderLedgerDaoTest {
    private lateinit var database: TradingDatabase
    private lateinit var dao: LocalOrderLedgerDao

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, TradingDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = database.localOrderLedgerDao()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun createIntentWithEvent_isAtomicAndRejectsDuplicateIdempotencyKey() = runBlocking {
        val first = intent(localOrderId = "local-1", idempotencyKey = "idem-1")
        assertTrue(dao.createIntentWithEvent(first, event("local-1", "INTENT_CREATED")))

        val duplicate = intent(localOrderId = "local-2", idempotencyKey = "idem-1")
        assertFalse(dao.createIntentWithEvent(duplicate, event("local-2", "INTENT_CREATED")))

        assertNotNull(dao.getIntent("local-1"))
        assertNull(dao.getIntent("local-2"))
    }

    @Test
    fun stateTransition_isGuardedByExpectedCurrentState() = runBlocking {
        val order = intent("local-3", "idem-3")
        assertTrue(dao.createIntentWithEvent(order, event("local-3", "INTENT_CREATED")))

        assertEquals(
            1,
            dao.transitionIfCurrent(
                localOrderId = "local-3",
                expectedStatuses = listOf("INTENT_CREATED"),
                newStatus = "SUBMISSION_SENT",
                updatedAtMillis = 200L
            )
        )
        assertEquals(
            0,
            dao.transitionIfCurrent(
                localOrderId = "local-3",
                expectedStatuses = listOf("INTENT_CREATED"),
                newStatus = "BROKER_ACCEPTED",
                updatedAtMillis = 300L
            )
        )
    }

    @Test
    fun uncertainSubmission_becomesUnknown_andIsNotAutomaticallyRetried() = runBlocking {
        val order = intent("local-4", "idem-4").copy(status = "SUBMISSION_SENT")
        assertTrue(dao.createIntentWithEvent(order, event("local-4", "SUBMISSION_SENT")))

        assertEquals(1, dao.markSubmissionUnknown("local-4", 400L))
        assertEquals("UNKNOWN", dao.getIntent("local-4")?.status)
        assertEquals(0, dao.markSubmissionUnknown("local-4", 500L))
    }

    @Test
    fun settlementEvidence_rejectsDuplicateLocalOrderAndBrokerOrderIds() = runBlocking {
        val order = intent("local-5", "idem-5")
        assertTrue(dao.createIntentWithEvent(order, event("local-5", "INTENT_CREATED")))

        assertEquals(1L, dao.insertSettlementIgnore(settlement("evidence-1", "local-5", "broker-5")))
        assertEquals(-1L, dao.insertSettlementIgnore(settlement("evidence-2", "local-5", "broker-6")))
        assertEquals("broker-5", dao.getSettlement("local-5")?.brokerOrderId)
    }


    @Test
    fun coordinatorRequiresStableIdempotencyKeyAndLocksRealMode() = runBlocking {
        var idCounter = 0
        val coordinator = LocalOrderExecutionCoordinator(
            ledger = dao,
            nowMillis = { 1_000L },
            newId = { "generated-${++idCounter}" }
        )

        val first = coordinator.createIntent(
            accountMode = "PRACTICE",
            instrument = "EURUSD",
            timeframe = "M1",
            direction = "CALL",
            amountMinor = 100,
            currencyCode = "USD",
            expirySeconds = 60,
            strategyId = "strategy-test",
            requestFingerprint = "request-1",
            idempotencyKey = "stable-request-1"
        )
        assertNotNull(first)

        val duplicate = coordinator.createIntent(
            accountMode = "PRACTICE",
            instrument = "EURUSD",
            timeframe = "M1",
            direction = "CALL",
            amountMinor = 100,
            currencyCode = "USD",
            expirySeconds = 60,
            strategyId = "strategy-test",
            requestFingerprint = "request-1",
            idempotencyKey = "stable-request-1"
        )
        assertNull(duplicate)

        try {
            coordinator.createIntent(
                accountMode = "REAL",
                instrument = "EURUSD",
                timeframe = "M1",
                direction = "CALL",
                amountMinor = 100,
                currencyCode = "USD",
                expirySeconds = 60,
                strategyId = "strategy-test",
                requestFingerprint = "request-real",
                idempotencyKey = "stable-real"
            )
            throw AssertionError("REAL mode must be rejected")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!.contains("REAL execution is locked"))
        }
    }

    @Test
    fun coordinatorPersistsBeforeSubmissionAndNeverRetriesUnknown() = runBlocking {
        var idCounter = 0
        val coordinator = LocalOrderExecutionCoordinator(
            ledger = dao,
            nowMillis = { 2_000L + idCounter },
            newId = { "coordinator-id-${++idCounter}" }
        )
        val intent = coordinator.createIntent(
            accountMode = "PRACTICE",
            instrument = "EURUSD",
            timeframe = "M1",
            direction = "PUT",
            amountMinor = 250,
            currencyCode = "USD",
            expirySeconds = 60,
            strategyId = "strategy-test",
            requestFingerprint = "request-uncertain",
            idempotencyKey = "stable-uncertain"
        )!!
        assertEquals("INTENT_CREATED", dao.getIntent(intent.localOrderId)?.status)
        assertTrue(coordinator.markSubmissionSent(intent.localOrderId))
        assertTrue(coordinator.markSubmissionUnknown(intent.localOrderId, "socket timeout"))
        assertFalse(coordinator.markSubmissionSent(intent.localOrderId))
        assertEquals("UNKNOWN", dao.getIntent(intent.localOrderId)?.status)
    }


    @Test
    fun coordinatorRequiresSubmissionBeforeBrokerAcceptance() = runBlocking {
        var idCounter = 0
        val coordinator = LocalOrderExecutionCoordinator(
            ledger = dao,
            nowMillis = { 3_000L + idCounter },
            newId = { "acceptance-id-${++idCounter}" }
        )
        val intent = coordinator.createIntent(
            accountMode = "PRACTICE",
            instrument = "EURUSD",
            timeframe = "M1",
            direction = "CALL",
            amountMinor = 100,
            currencyCode = "USD",
            expirySeconds = 60,
            strategyId = "strategy-test",
            requestFingerprint = "acceptance-request",
            idempotencyKey = "acceptance-idem"
        )!!
        assertFalse(coordinator.recordBrokerAccepted(intent.localOrderId, "broker-too-early"))
        assertTrue(coordinator.markSubmissionSent(intent.localOrderId))
        assertTrue(coordinator.recordBrokerAccepted(intent.localOrderId, "broker-confirmed-1"))
        assertFalse(coordinator.recordBrokerAccepted(intent.localOrderId, "broker-confirmed-2"))
        val saved = dao.getIntent(intent.localOrderId)
        assertEquals("BROKER_ACCEPTED", saved?.status)
        assertEquals("broker-confirmed-1", saved?.brokerOrderId)
    }


    @Test
    fun startupRecoveryMarksInFlightOrdersUnknownWithoutRetry() = runBlocking {
        val inFlight = intent("restart-1", "restart-idem-1").copy(status = "SUBMISSION_SENT")
        val accepted = intent("restart-2", "restart-idem-2").copy(
            status = "BROKER_ACCEPTED",
            brokerOrderId = "broker-restart-2"
        )
        assertTrue(dao.createIntentWithEvent(inFlight, event("restart-1", "SUBMISSION_SENT")))
        assertTrue(dao.createIntentWithEvent(accepted, event("restart-2", "BROKER_ACCEPTED")))

        val recovered = dao.recoverInterruptedSubmissions(9_000L)
        assertEquals(1, recovered)
        assertEquals("UNKNOWN", dao.getIntent("restart-1")?.status)
        assertEquals("BROKER_ACCEPTED", dao.getIntent("restart-2")?.status)
        assertEquals(0, dao.recoverInterruptedSubmissions(10_000L))
    }

    private fun intent(localOrderId: String, idempotencyKey: String) = LocalOrderIntentEntity(
        localOrderId = localOrderId,
        idempotencyKey = idempotencyKey,
        accountMode = "PRACTICE",
        instrument = "EURUSD",
        timeframe = "M1",
        direction = "CALL",
        amountMinor = 100,
        currencyCode = "USD",
        expirySeconds = 60,
        strategyId = "strategy-test",
        requestFingerprint = "fingerprint-$localOrderId",
        status = "INTENT_CREATED",
        createdAtMillis = 100L,
        updatedAtMillis = 100L
    )

    private fun event(localOrderId: String, state: String) = LocalOrderLifecycleEventEntity(
        eventId = "event-$localOrderId-$state",
        localOrderId = localOrderId,
        eventType = state,
        fromState = null,
        toState = state,
        source = "LOCAL",
        evidenceLevel = "LOCAL_OBSERVED",
        detail = "test",
        occurredAtMillis = 100L
    )

    private fun settlement(evidenceId: String, localOrderId: String, brokerOrderId: String) =
        LocalSettlementEvidenceEntity(
            evidenceId = evidenceId,
            localOrderId = localOrderId,
            brokerOrderId = brokerOrderId,
            outcome = "WIN",
            stakeMinor = 100,
            payoutMinor = 180,
            netPnlMinor = 80,
            currencyCode = "USD",
            evidenceLevel = "BROKER_CONFIRMED",
            brokerSettledAtMillis = 600L,
            evidenceHash = "sha256-$evidenceId",
            recordedAtMillis = 700L
        )
}
