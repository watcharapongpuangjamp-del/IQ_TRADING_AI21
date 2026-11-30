package com.example.data.remote

import com.example.model.TradingInvestmentMode
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class IqOptionExpiryMappingTest {
    private val bangkok = ZoneId.of("Asia/Bangkok")

    @Test
    fun binaryFifteenMinuteContractUsesNextEligibleBrokerSlot() {
        val openedAt = LocalDateTime.of(2026, 12, 1, 4, 18, 44)
            .atZone(bangkok)
            .toEpochSecond()
        val expectedExpiry = LocalDateTime.of(2026, 12, 1, 4, 45, 0)
            .atZone(bangkok)
            .toEpochSecond()

        val (expiryEpoch, optionTypeId) =
            IqOptionProtocolCodec.computeExpirationTimestamp(openedAt, 900)

        assertEquals(1, optionTypeId)
        assertEquals(expectedExpiry, expiryEpoch)
        assertEquals(1_576L, expiryEpoch - openedAt)
    }

    @Test
    fun binaryExpiryIsNotTreatedAsExactElapsedDuration() {
        val openedAt = LocalDateTime.of(2026, 12, 1, 4, 18, 44)
            .atZone(bangkok)
            .toEpochSecond()

        val (expiryEpoch, _) =
            IqOptionProtocolCodec.computeExpirationTimestamp(openedAt, 900)

        // A 15-minute Binary selection can legitimately remain open for 26m16s
        // because IQ Option aligns classic Binary contracts to 15-minute slots.
        assertEquals(1_576L, expiryEpoch - openedAt)
    }

    @Test
    fun phaseC1DurationPolicyAcceptsOnlyUserSelectedBrokerVerifiedBinaryExpiry() {
        listOf(60, 120, 180, 300, 600).forEach { requestedDuration ->
            val error = runCatching {
                IqOptionProtocolCodec.selectDurationSeconds(
                    mode = TradingInvestmentMode.BINARY,
                    preferredDurationSeconds = requestedDuration,
                    confidenceScore = 74,
                    marketRegime = "TRENDING_DOWN"
                )
            }.exceptionOrNull()
            assertEquals(true, error is IllegalArgumentException)
        }
        assertEquals(
            900,
            IqOptionProtocolCodec.selectDurationSeconds(
                mode = TradingInvestmentMode.BINARY,
                preferredDurationSeconds = 900,
                confidenceScore = 74,
                marketRegime = "TRENDING_DOWN"
            )
        )
        assertEquals(
            listOf(900),
            IqOptionProtocolCodec.supportedDurationsForMode(TradingInvestmentMode.BINARY)
        )
    }

    @Test
    fun phaseC1RejectsUnverifiedBinaryDurationInsteadOfSilentlyChangingIt() {
        val error = runCatching {
            IqOptionProtocolCodec.requestedExpirySecondsForMode(
                TradingInvestmentMode.BINARY,
                selectedExpirySeconds = 300
            )
        }.exceptionOrNull()
        assertEquals(true, error is IllegalArgumentException)
    }

    @Test
    fun phaseC1AcceptsOnlyVerifiedClassicBinaryDuration() {
        assertEquals(
            900,
            IqOptionProtocolCodec.requestedExpirySecondsForMode(
                TradingInvestmentMode.BINARY,
                selectedExpirySeconds = 900
            )
        )
    }
}
