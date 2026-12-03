package com.example.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/**
 * Durable local intent created before any broker network submission.
 * Money is stored in integer minor units to avoid binary floating-point accounting.
 * Never store credentials or session tokens in this table.
 */
@Entity(
    tableName = "local_order_intents",
    indices = [
        Index(value = ["idempotencyKey"], unique = true),
        Index(value = ["status", "createdAtMillis"]),
        Index(value = ["accountMode", "createdAtMillis"])
    ]
)
data class LocalOrderIntentEntity(
    @androidx.room.PrimaryKey val localOrderId: String,
    val idempotencyKey: String,
    val accountMode: String,
    val instrument: String,
    val timeframe: String,
    val direction: String,
    val amountMinor: Long,
    val currencyCode: String,
    val expirySeconds: Int,
    val strategyId: String,
    val requestFingerprint: String,
    val status: String,
    val brokerOrderId: String? = null,
    val createdAtMillis: Long,
    val updatedAtMillis: Long
)

/** Append-only evidence of local and broker order lifecycle transitions. */
@Entity(
    tableName = "local_order_lifecycle_events",
    indices = [Index(value = ["localOrderId", "occurredAtMillis"])]
)
data class LocalOrderLifecycleEventEntity(
    @androidx.room.PrimaryKey val eventId: String,
    val localOrderId: String,
    val eventType: String,
    val fromState: String?,
    val toState: String,
    val source: String,
    val evidenceLevel: String,
    val detail: String,
    val occurredAtMillis: Long
)

/**
 * Broker-confirmed settlement evidence. A local estimate must not be inserted here.
 * netPnlMinor is the broker-confirmed net result in currency minor units.
 */
@Entity(
    tableName = "local_settlement_evidence",
    indices = [
        Index(value = ["localOrderId"], unique = true),
        Index(value = ["brokerOrderId"], unique = true)
    ]
)
data class LocalSettlementEvidenceEntity(
    @androidx.room.PrimaryKey val evidenceId: String,
    val localOrderId: String,
    val brokerOrderId: String,
    val outcome: String,
    val stakeMinor: Long,
    val payoutMinor: Long,
    val netPnlMinor: Long,
    val currencyCode: String,
    val evidenceLevel: String,
    val brokerSettledAtMillis: Long,
    val evidenceHash: String,
    val recordedAtMillis: Long
)

@Dao
interface LocalOrderLedgerDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIntentIgnore(intent: LocalOrderIntentEntity): Long

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun appendLifecycleEvent(event: LocalOrderLifecycleEventEntity)

    /** Returns false when the idempotency key or local order ID already exists. */
    @Transaction
    suspend fun createIntentWithEvent(
        intent: LocalOrderIntentEntity,
        event: LocalOrderLifecycleEventEntity
    ): Boolean {
        val insertedRowId = insertIntentIgnore(intent)
        if (insertedRowId == -1L) return false
        appendLifecycleEvent(event)
        return true
    }

    @Query("SELECT * FROM local_order_intents WHERE localOrderId = :localOrderId LIMIT 1")
    suspend fun getIntent(localOrderId: String): LocalOrderIntentEntity?

    @Query("SELECT * FROM local_order_intents WHERE status IN (:statuses) ORDER BY createdAtMillis ASC")
    fun observeOrdersInStates(statuses: List<String>): Flow<List<LocalOrderIntentEntity>>

    @Query("SELECT * FROM local_order_intents WHERE status IN (:statuses) ORDER BY createdAtMillis ASC")
    suspend fun getOrdersInStates(statuses: List<String>): List<LocalOrderIntentEntity>

    @Query("SELECT * FROM local_order_lifecycle_events WHERE localOrderId = :localOrderId ORDER BY occurredAtMillis ASC")
    fun observeLifecycle(localOrderId: String): Flow<List<LocalOrderLifecycleEventEntity>>

    @Query(
        "UPDATE local_order_intents SET status = :newStatus, updatedAtMillis = :updatedAtMillis " +
            "WHERE localOrderId = :localOrderId AND status IN (:expectedStatuses)"
    )
    suspend fun transitionIfCurrent(
        localOrderId: String,
        expectedStatuses: List<String>,
        newStatus: String,
        updatedAtMillis: Long
    ): Int

    @Query(
        "UPDATE local_order_intents SET status = 'UNKNOWN', updatedAtMillis = :updatedAtMillis " +
            "WHERE localOrderId = :localOrderId AND status IN ('SUBMISSION_SENT', 'SUBMITTED')"
    )
    suspend fun markSubmissionUnknown(localOrderId: String, updatedAtMillis: Long): Int

    @Transaction
    suspend fun transitionWithEvent(
        localOrderId: String,
        expectedStatuses: List<String>,
        newStatus: String,
        updatedAtMillis: Long,
        event: LocalOrderLifecycleEventEntity
    ): Boolean {
        val changed = transitionIfCurrent(localOrderId, expectedStatuses, newStatus, updatedAtMillis)
        if (changed != 1) return false
        appendLifecycleEvent(event)
        return true
    }

    @Transaction
    suspend fun markUnknownWithEvent(
        localOrderId: String,
        updatedAtMillis: Long,
        event: LocalOrderLifecycleEventEntity
    ): Boolean {
        val changed = markSubmissionUnknown(localOrderId, updatedAtMillis)
        if (changed != 1) return false
        appendLifecycleEvent(event)
        return true
    }

    /**
     * On process restart, any submission that was in-flight cannot be assumed rejected.
     * Move it to UNKNOWN and append evidence; never resubmit automatically.
     */
    @Transaction
    suspend fun recoverInterruptedSubmissions(recoveredAtMillis: Long): Int {
        val interrupted = getOrdersInStates(listOf("SUBMISSION_SENT", "SUBMITTED"))
        var recovered = 0
        interrupted.forEach { order ->
            val event = LocalOrderLifecycleEventEntity(
                eventId = "recovery-${order.localOrderId}-$recoveredAtMillis",
                localOrderId = order.localOrderId,
                eventType = "UNKNOWN",
                fromState = order.status,
                toState = "UNKNOWN",
                source = "APP_STARTUP_RECOVERY",
                evidenceLevel = "LOCAL_OBSERVED",
                detail = "Process restarted during broker submission; reconciliation required; no retry performed",
                occurredAtMillis = recoveredAtMillis
            )
            if (markUnknownWithEvent(order.localOrderId, recoveredAtMillis, event)) recovered++
        }
        return recovered
    }

    @Transaction
    suspend fun attachBrokerOrderWithEvent(
        localOrderId: String,
        brokerOrderId: String,
        expectedStatuses: List<String>,
        status: String,
        updatedAtMillis: Long,
        event: LocalOrderLifecycleEventEntity
    ): Boolean {
        val changed = attachBrokerOrder(localOrderId, brokerOrderId, expectedStatuses, status, updatedAtMillis)
        if (changed != 1) return false
        appendLifecycleEvent(event)
        return true
    }

    @Query(
        "UPDATE local_order_intents SET brokerOrderId = :brokerOrderId, status = :status, " +
            "updatedAtMillis = :updatedAtMillis WHERE localOrderId = :localOrderId " +
            "AND status IN (:expectedStatuses)"
    )
    suspend fun attachBrokerOrder(
        localOrderId: String,
        brokerOrderId: String,
        expectedStatuses: List<String>,
        status: String,
        updatedAtMillis: Long
    ): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSettlementIgnore(evidence: LocalSettlementEvidenceEntity): Long

    @Query("SELECT * FROM local_settlement_evidence WHERE localOrderId = :localOrderId LIMIT 1")
    suspend fun getSettlement(localOrderId: String): LocalSettlementEvidenceEntity?
}
