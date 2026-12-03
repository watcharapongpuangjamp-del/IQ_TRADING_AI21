package com.example.data.broker

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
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
    fun rejectsProfileWithoutPracticeBalance() {
        val frame = JSONObject().put(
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
}
