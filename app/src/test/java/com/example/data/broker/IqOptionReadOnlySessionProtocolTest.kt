package com.example.data.broker

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class IqOptionReadOnlySessionProtocolTest {

    @Test
    fun profileParserFindsPracticeTypeFour() {
        val frame = JSONObject()
            .put("name", "profile")
            .put(
                "msg",
                JSONObject()
                    .put("user_id", 12345)
                    .put(
                        "balances",
                        JSONArray()
                            .put(JSONObject().put("id", 111).put("type", 1))
                            .put(JSONObject().put("id", 222).put("type", 4))
                    )
            )

        val profile = IqOptionReadOnlySessionProtocol.parseProfileMessage(frame)
        assertEquals("12345", profile.userId)
        assertEquals("222", profile.requireSinglePracticeBalance().balanceId)
    }

    @Test
    fun profileParserSupportsNestedResultPayload() {
        val frame = JSONObject()
            .put("name", "profile")
            .put(
                "msg",
                JSONObject().put(
                    "result",
                    JSONObject().put(
                        "balances",
                        JSONArray().put(JSONObject().put("id", "practice-id").put("type", 4))
                    )
                )
            )

        val profile = IqOptionReadOnlySessionProtocol.parseProfileMessage(frame)
        assertEquals("practice-id", profile.requireSinglePracticeBalance().balanceId)
    }

    @Test
    fun rejectsUnexpectedMessageWhenParsingProfile() {
        val frame = JSONObject()
            .put("name", "timeSync")
            .put("msg", 123456789)

        assertThrows(IllegalArgumentException::class.java) {
            IqOptionReadOnlySessionProtocol.parseProfileMessage(frame)
        }
    }

    @Test
    fun rejectsProfileWithoutPracticeBalance() {
        val frame = JSONObject().put(
            "name", "profile"
        ).put(
            "msg",
            JSONObject().put(
                "balances",
                JSONArray().put(JSONObject().put("id", "real-id").put("type", 1))
            )
        )

        val profile = IqOptionReadOnlySessionProtocol.parseProfileMessage(frame)
        assertThrows(IllegalArgumentException::class.java) {
            profile.requireSinglePracticeBalance()
        }
    }

    @Test
    fun rejectsAmbiguousMultiplePracticeBalances() {
        val frame = JSONObject().put(
            "name", "profile"
        ).put(
            "msg",
            JSONObject().put(
                "balances",
                JSONArray()
                    .put(JSONObject().put("id", "practice-a").put("type", 4))
                    .put(JSONObject().put("id", "practice-b").put("type", 4))
            )
        )

        val profile = IqOptionReadOnlySessionProtocol.parseProfileMessage(frame)
        assertThrows(IllegalArgumentException::class.java) {
            profile.requireSinglePracticeBalance()
        }
    }

    @Test
    fun parsesBalanceAmountAndCurrency() {
        val frame = JSONObject().put(
            "name", "balances"
        ).put(
            "msg",
            JSONArray().put(
                JSONObject()
                    .put("id", "practice-id")
                    .put("amount", 10000.5)
                    .put("currency", "USD")
            )
        )

        val balances = IqOptionReadOnlySessionProtocol.parseBalancesMessage(frame)
        assertEquals(1, balances.size)
        assertEquals("practice-id", balances.single().balanceId)
        assertEquals(10000.5, balances.single().amount, 0.000001)
        assertEquals("USD", balances.single().currencyCode)
    }

    @Test
    fun rejectsInvalidCurrencyInBalanceResponse() {
        val frame = JSONObject().put(
            "name", "balances"
        ).put(
            "msg",
            JSONArray().put(
                JSONObject()
                    .put("id", "practice-id")
                    .put("amount", 100.0)
                    .put("currency", "US")
            )
        )

        assertThrows(IllegalArgumentException::class.java) {
            IqOptionReadOnlySessionProtocol.parseBalancesMessage(frame)
        }
    }

    @Test
    fun rejectsUnexpectedMessageWhenParsingBalances() {
        val frame = JSONObject()
            .put("name", "profile")
            .put("msg", JSONArray())

        assertThrows(IllegalArgumentException::class.java) {
            IqOptionReadOnlySessionProtocol.parseBalancesMessage(frame)
        }
    }

    @Test
    fun acceptsOnlyPositiveFiniteNumericTimeSync() {
        val valid = JSONObject().put("name", "timeSync").put("msg", 1_800_000_000)
        assertNotNull(IqOptionReadOnlySessionProtocol.parseTimeSyncTimestamp(valid))

        val text = JSONObject().put("name", "timeSync").put("msg", "unknown")
        val zero = JSONObject().put("name", "timeSync").put("msg", 0)
        val negative = JSONObject().put("name", "timeSync").put("msg", -1)
        val wrongEvent = JSONObject().put("name", "profile").put("msg", 1_800_000_000)

        assertNull(IqOptionReadOnlySessionProtocol.parseTimeSyncTimestamp(text))
        assertNull(IqOptionReadOnlySessionProtocol.parseTimeSyncTimestamp(zero))
        assertNull(IqOptionReadOnlySessionProtocol.parseTimeSyncTimestamp(negative))
        assertNull(IqOptionReadOnlySessionProtocol.parseTimeSyncTimestamp(wrongEvent))
    }

    @Test
    fun detectsTerminalBrokerConnectionStatesCaseInsensitively() {
        val authFailed = JSONObject().put(
            "name", "connection-state"
        ).put("msg", JSONObject().put("state", "AUTH_FAILED"))
        val disconnected = JSONObject().put(
            "name", "connection-state"
        ).put("msg", JSONObject().put("state", "disconnected"))
        val connected = JSONObject().put(
            "name", "connection-state"
        ).put("msg", JSONObject().put("state", "connected"))
        val unrelated = JSONObject().put("name", "timeSync").put("msg", 123)

        assertTrue(IqOptionReadOnlySessionProtocol.isTerminalConnectionState(authFailed))
        assertTrue(IqOptionReadOnlySessionProtocol.isTerminalConnectionState(disconnected))
        assertFalse(IqOptionReadOnlySessionProtocol.isTerminalConnectionState(connected))
        assertFalse(IqOptionReadOnlySessionProtocol.isTerminalConnectionState(unrelated))
    }
}
