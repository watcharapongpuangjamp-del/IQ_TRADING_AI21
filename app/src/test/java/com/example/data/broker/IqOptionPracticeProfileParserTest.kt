package com.example.data.broker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class IqOptionPracticeProfileParserTest {

    @Test
    fun parsesPracticeAndRealBalancesButSelectsOnlyPractice() {
        val raw = """
            {
              "name":"profile",
              "msg":{
                "user_id":12345,
                "balance_id":"practice-77",
                "balances":[
                  {"id":"real-12","type":1,"currency":"USD","amount":25.50},
                  {"id":"practice-77","type":4,"currency":"USD","amount":10000.00}
                ]
              }
            }
        """.trimIndent()

        val profile = IqOptionPracticeProfileParser.parseProfileMessage(raw)
        assertTrue(profile != null)
        assertEquals("12345", profile?.userId)
        assertEquals("practice-77", profile?.selectedBalanceId)
        assertEquals("practice-77", profile?.let(IqOptionPracticeProfileParser::findPracticeBalance)?.id)
    }

    @Test
    fun unwrapsNestedResultProfilePayload() {
        val raw = """
            {
              "name":"profile",
              "msg":{
                "result":{
                  "balance_id":"p-1",
                  "balances":[{"id":"p-1","type":4,"currency":"THB"}]
                }
              }
            }
        """.trimIndent()

        val profile = IqOptionPracticeProfileParser.parseProfileMessage(raw)
        assertEquals(
            PracticeProfileCheck.Verified("p-1", BrokerProfileBalance("p-1", 4, "THB", null)),
            IqOptionPracticeProfileParser.verifySelectedPracticeBalance(profile, "p-1")
        )
    }

    @Test
    fun refusesWhenSelectedIdDoesNotMatchPracticeId() {
        val raw = """
            {
              "name":"profile",
              "msg":{
                "balance_id":"real-1",
                "balances":[
                  {"id":"real-1","type":1},
                  {"id":"practice-1","type":4}
                ]
              }
            }
        """.trimIndent()

        val profile = IqOptionPracticeProfileParser.parseProfileMessage(raw)
        assertEquals(
            PracticeProfileCheck.SelectedBalanceMismatch,
            IqOptionPracticeProfileParser.verifySelectedPracticeBalance(profile, "practice-1")
        )
    }

    @Test
    fun refusesWhenNoPracticeBalanceExists() {
        val raw = """
            {
              "name":"profile",
              "msg":{"balance_id":"r-1","balances":[{"id":"r-1","type":1}]}
            }
        """.trimIndent()

        val profile = IqOptionPracticeProfileParser.parseProfileMessage(raw)
        assertEquals(
            PracticeProfileCheck.NoPracticeBalance,
            IqOptionPracticeProfileParser.verifySelectedPracticeBalance(profile, "p-1")
        )
    }

    @Test
    fun refusesMalformedOrUnexpectedFrames() {
        assertEquals(null, IqOptionPracticeProfileParser.parseProfileMessage("{broken"))
        assertEquals(null, IqOptionPracticeProfileParser.parseProfileMessage("""{"name":"timeSync","msg":123}"""))
        assertEquals(null, IqOptionPracticeProfileParser.parseProfileMessage("""{"name":"profile","msg":{"balances":[{"type":4}]}}"""))
    }
}
