package com.example

import android.content.Context
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.example.ui.AppNavigation
import com.example.ui.theme.IQTradingTheme
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ExampleRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  @Before
  fun resetPracticeAuthState() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    com.example.security.SecureCredentialVault(context).clearPracticeSession(clearSavedCredentials = true)
  }

  @Test
  fun `read string from context`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val appName = context.getString(R.string.app_name)
    assertEquals("IQ Trading AI", appName)
  }

  @Test
  fun `app navigation shows practice sign in on launch and enters terminal via quick demo`() {
    composeTestRule.setContent {
      IQTradingTheme {
        AppNavigation()
      }
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("auth_mode_iq_direct").assertExists()
    composeTestRule.onNodeWithTag("auth_signin_button").assertExists()
    composeTestRule.onNodeWithTag("auth_quick_demo_button").assertExists()
    composeTestRule.onNodeWithTag("auth_email_input").assertExists()
    composeTestRule.onNodeWithTag("auth_password_input").assertExists()

    composeTestRule.onNodeWithTag("auth_quick_demo_button").performScrollTo().performClick()
    composeTestRule.waitUntil(timeoutMillis = 5_000L) {
      composeTestRule.onAllNodesWithTag("nav_terminal").fetchSemanticsNodes().isNotEmpty()
    }
    composeTestRule.onNodeWithTag("nav_terminal").assertExists()

    composeTestRule.onNodeWithTag("nav_settings_docs").performClick()
    composeTestRule.waitUntil(timeoutMillis = 5_000L) {
      composeTestRule.onAllNodesWithTag("practice_account_card").fetchSemanticsNodes().isNotEmpty()
    }
    composeTestRule.onNodeWithTag("practice_account_card").assertExists()
    composeTestRule.onNodeWithTag("sync_practice_balance_button").assertExists()
    composeTestRule.onNodeWithTag("sign_out_button").assertExists()
  }

  @Test
  fun `iq option direct protocol codec and practice lock enforce 2fa and strict type 4 isolation`() =
    kotlinx.coroutines.runBlocking {
      val codec = com.example.data.remote.IqOptionProtocolCodec

      // 1. Auth JSON + Set-Cookie parsing + 2FA challenge + secret redaction
      val okJson = codec.parseAuthResponse(
        statusCode = 200,
        rawBody = """{"code":"success","data":{"ssid":"ssid_token_abc123"}}"""
      )
      org.junit.Assert.assertTrue(okJson is com.example.data.remote.AuthParseResult.Success)
      assertEquals("ssid_token_abc123", (okJson as com.example.data.remote.AuthParseResult.Success).ssid)

      val okCookie = codec.parseAuthResponse(
        statusCode = 200,
        rawBody = """{"code":"success","data":{}}""",
        setCookieHeaders = listOf("ssid=cookie_ssid_789; Path=/; HttpOnly")
      )
      assertEquals("cookie_ssid_789", (okCookie as com.example.data.remote.AuthParseResult.Success).ssid)

      val twoFa = codec.parseAuthResponse(
        statusCode = 200,
        rawBody = """{"code":"verify_required","data":{"token":"tf_xyz_99","method":"sms"}}"""
      )
      org.junit.Assert.assertTrue(twoFa is com.example.data.remote.AuthParseResult.RequiresTwoFactor)
      assertEquals("tf_xyz_99", (twoFa as com.example.data.remote.AuthParseResult.RequiresTwoFactor).token)

      val badAuth = codec.parseAuthResponse(
        statusCode = 401,
        rawBody = """{"code":"invalid_credentials","message":"Wrong pass SuperSecretPw!"}""",
        secretsToRedact = arrayOf("SuperSecretPw!")
      )
      org.junit.Assert.assertTrue(badAuth is com.example.data.remote.AuthParseResult.Failure)
      val failMsg = (badAuth as com.example.data.remote.AuthParseResult.Failure).message
      org.junit.Assert.assertFalse(failMsg.contains("SuperSecretPw!"))
      org.junit.Assert.assertTrue(failMsg.contains("[REDACTED]"))

      // 2. Strict PRACTICE balance (type == 4) isolation — reject REAL-only accounts (type == 1)
      val realOnlyBalances = org.json.JSONArray("""[{"id":1001,"type":1,"amount":5000.0,"currency":"USD"}]""")
      assertEquals(null, codec.selectPracticeBalance(realOnlyBalances))

      val mixedBalances = org.json.JSONArray(
        """[{"id":1001,"type":1,"amount":99999.0,"currency":"USD"},{"id":44444,"type":4,"amount":8750.5,"currency":"USD"}]"""
      )
      val picked = codec.selectPracticeBalance(mixedBalances)
      org.junit.Assert.assertNotNull(picked)
      assertEquals(44444L, picked?.balanceId)
      assertEquals(8750.5, picked?.amount ?: 0.0, 1e-6)
      assertEquals("USD", picked?.currency)

      // 3. OTC fallback active IDs & candle parsing
      val candleArr = org.json.JSONArray(
        """[{"from":1700000000,"open":1.0840,"close":1.0845,"max":1.0848,"min":1.0838,"volume":110}]"""
      )
      val parsedCandles = codec.parseCandlesArray(candleArr)
      assertEquals(1, parsedCandles.size)
      assertEquals(1_700_000_000_000L, parsedCandles.first().timestampMillis)

      // 4. Open-option payload & settlement parsing
      val openBody = codec.buildOpenOptionBody(44444L, 1, 3, "CALL", 1_700_000_100L, 25.0, 85)
      assertEquals(44444L, openBody.getLong("user_balance_id"))
      assertEquals("call", openBody.getString("direction"))

      val winMsg = org.json.JSONObject(
        """{"id":987654,"is_closed":true,"win":"win","amount":25.0,"win_amount":46.25,"value":1.0845,"close_value":1.0852}"""
      )
      val settlement = codec.parseOptionSettlement(winMsg, fallbackStake = 25.0, fallbackEntryPrice = 1.0845)
      org.junit.Assert.assertNotNull(settlement)
      org.junit.Assert.assertTrue(settlement?.won == true)
      assertEquals(21.25, settlement?.pnl ?: 0.0, 1e-6)
      assertEquals(1.0852, settlement?.exitPrice ?: 0.0, 1e-6)

      val loseMsg = org.json.JSONObject(
        """{"id":987655,"is_closed":true,"win":"loose","amount":25.0,"win_amount":0.0,"value":1.0850,"close_value":1.0842}"""
      )
      val lossSettlement = codec.parseOptionSettlement(loseMsg, fallbackStake = 25.0, fallbackEntryPrice = 1.0850)
      org.junit.Assert.assertFalse(lossSettlement?.won == true)
      assertEquals(-25.0, lossSettlement?.pnl ?: 0.0, 1e-6)

      // 5. Real local HttpServer integration probe with IqOptionDirectClient (2FA & 401 fail-closed)
      val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
      server.createContext("/api/v2/login") { ex ->
        val reqStr = ex.requestBody.bufferedReader().readText()
        val (code, respJson) = if (reqStr.contains("wrong_pw")) {
          401 to """{"code":"invalid_credentials","message":"Invalid credentials"}"""
        } else {
          200 to """{"code":"verify_required","data":{"token":"local_tf_123","method":"sms"}}"""
        }
        val bytes = respJson.toByteArray(Charsets.UTF_8)
        ex.responseHeaders.add("Content-Type", "application/json")
        ex.sendResponseHeaders(code, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
      }
      server.start()
      try {
        val base = "http://127.0.0.1:${server.address.port}"
        val directClient = com.example.data.remote.IqOptionDirectClient(
          loginUrl = "$base/api/v2/login",
          verify2faUrl = "$base/api/v2/verify/2fa",
          wsUrl = "ws://127.0.0.1:${server.address.port}/ws"
        )
        val errOutcome = directClient.signInAndConnect("trader@iqoption.com", "wrong_pw")
        org.junit.Assert.assertTrue(errOutcome is com.example.data.remote.IqOptionAuthOutcome.Error)
        org.junit.Assert.assertFalse(directClient.isConnected)

        val tfOutcome = directClient.signInAndConnect("trader@iqoption.com", "right_pw")
        org.junit.Assert.assertTrue(tfOutcome is com.example.data.remote.IqOptionAuthOutcome.RequiresTwoFactor)
        assertEquals("local_tf_123", (tfOutcome as com.example.data.remote.IqOptionAuthOutcome.RequiresTwoFactor).twoFactorToken)
      } finally {
        server.stop(0)
      }

      // 6. get-initialization-data parsing & OTC auto-fallback when EUR/USD regular is closed/suspended
      val nowSec = 1_700_000_000L
      val initJson = org.json.JSONObject(
        """
        {
          "turbo": {
            "actives": {
              "1": {
                "id": 1,
                "name": "front.EURUSD",
                "enabled": false,
                "is_suspended": true,
                "option": {"profit": {"commission": 15}}
              },
              "76": {
                "id": 76,
                "name": "front.EURUSD-OTC",
                "enabled": true,
                "is_suspended": false,
                "schedule": [[1699999000, 1700010000]],
                "option": {"profit": {"commission": 13}}
              }
            }
          },
          "binary": {
            "actives": {}
          }
        }
        """.trimIndent()
      )
      val snap = codec.parseInitializationData(initJson, nowSec)
      org.junit.Assert.assertNotNull(snap)
      val targets = codec.resolveTradableTargets("EUR/USD", 60, snap)
      org.junit.Assert.assertTrue(targets.isNotEmpty())
      assertEquals(76, targets.first().activeId)
      assertEquals(87, targets.first().profitPercent)
      org.junit.Assert.assertTrue(targets.first().isOtc)
      val openHints = codec.summarizeOpenSupportedPairs(snap)
      org.junit.Assert.assertTrue(openHints.any { it.contains("EUR/USD") })

      // 7. Digital Option SPT / nearest-strike selector
      val digInstArr = org.json.JSONArray(
        """
        [
          {
            "period": 60,
            "expiration": 1700000120,
            "deadtime": 30,
            "data": [
              {"direction": "put", "symbol": "do1A_OTM", "strike": "1.08950", "instrument_index": 11},
              {"direction": "put", "symbol": "do1A_SPT", "strike": "1.08867", "instrument_index": 12}
            ]
          }
        ]
        """.trimIndent()
      )
      val digPicked = codec.selectDigitalInstrument(
        instrumentsArray = digInstArr,
        activeId = 1,
        activeLabel = "EUR/USD (Digital #1)",
        direction = "PUT",
        periodSec = 60,
        spotPrice = 1.08867,
        nowEpochSec = nowSec
      )
      org.junit.Assert.assertNotNull(digPicked)
      assertEquals("do1A_SPT", digPicked?.instrumentId)
      assertEquals(12L, digPicked?.instrumentIndex)

      // 8. scheduleOpen == false on regular EURUSD forces open EURUSD-OTC first & error response extraction
      val closedRegularJson = org.json.JSONObject(
        """
        {
          "turbo": {
            "actives": {
              "1": {
                "id": 1,
                "name": "front.EURUSD",
                "enabled": true,
                "is_suspended": false,
                "schedule": [[1699990000, 1699995000]],
                "option": {"profit": {"commission": 15}}
              },
              "76": {
                "id": 76,
                "name": "front.EURUSD-OTC",
                "enabled": true,
                "is_suspended": false,
                "schedule": [[1699990000, 1700010000]],
                "option": {"profit": {"commission": 13}}
              }
            }
          },
          "binary": {"actives": {}}
        }
        """.trimIndent()
      )
      val closedSnap = codec.parseInitializationData(closedRegularJson, nowSec)
      org.junit.Assert.assertNotNull(closedSnap)
      val resolvedTargets = codec.resolveTradableTargets("EUR/USD", 30, closedSnap)
      org.junit.Assert.assertTrue(resolvedTargets.isNotEmpty())
      assertEquals(76, resolvedTargets.first().activeId)
      org.junit.Assert.assertTrue(resolvedTargets.first().isTradableNow)

      val errAck = codec.parseOpenOptionResponse(
        frame = org.json.JSONObject("""{"status":4001,"msg":{"error":"Commission changed"}}"""),
        expiredEpochSec = 1_700_000_100L,
        optionTypeId = 3,
        activeId = 76,
        fallbackEntryPrice = 1.085
      )
      org.junit.Assert.assertFalse(errAck.accepted)
      assertEquals("Commission changed", errAck.rejectedReason)
    }

  @Test
  fun `selecting otc instrument chip syncs execution header and places practice call with inline feedback`() {
    composeTestRule.setContent {
      IQTradingTheme {
        AppNavigation()
      }
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("auth_quick_demo_button").performScrollTo().performClick()
    composeTestRule.waitUntil(timeoutMillis = 5_000L) {
      composeTestRule.onAllNodesWithTag("instrument_EUR_USD-OTC").fetchSemanticsNodes().isNotEmpty()
    }

    composeTestRule.onNodeWithTag("instrument_EUR_USD-OTC").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("terminal_lazy_column")
      .performScrollToNode(hasTestTag("terminal_execution_card"))
    composeTestRule.waitUntil(timeoutMillis = 5_000L) {
      composeTestRule.onAllNodesWithTag("manual_call_button").fetchSemanticsNodes().isNotEmpty()
    }

    composeTestRule.onNodeWithTag("manual_call_button").performScrollTo().performClick()
    composeTestRule.waitUntil(timeoutMillis = 8_000L) {
      org.robolectric.shadows.ShadowLooper.shadowMainLooper()
        .idleFor(250, java.util.concurrent.TimeUnit.MILLISECONDS)
      composeTestRule.onAllNodesWithTag("order_feedback_banner").fetchSemanticsNodes().isNotEmpty()
    }
    composeTestRule.onNodeWithTag("order_feedback_banner").performScrollTo().assertExists()
  }

  @Test
  fun `terminal command console executes help and status commands safely in practice mode`() {
    composeTestRule.setContent {
      IQTradingTheme {
        AppNavigation()
      }
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("auth_quick_demo_button").performScrollTo().performClick()
    composeTestRule.waitUntil(timeoutMillis = 5_000L) {
      composeTestRule.onAllNodesWithTag("terminal_lazy_column").fetchSemanticsNodes().isNotEmpty()
    }

    composeTestRule.onNodeWithTag("terminal_lazy_column")
      .performScrollToNode(hasTestTag("terminal_command_card"))
    composeTestRule.onNodeWithTag("terminal_command_card").assertExists()

    composeTestRule.onNodeWithTag("terminal_command_input").performScrollTo().performTextInput("help")
    composeTestRule.onNodeWithTag("terminal_command_send_button").performScrollTo().performClick()

    composeTestRule.waitUntil(timeoutMillis = 5_000L) {
      composeTestRule.onAllNodesWithTag("terminal_command_output_list").fetchSemanticsNodes().isNotEmpty()
    }
    composeTestRule.onNodeWithText("TERMINAL COMMAND CONSOLE").assertExists()
  }

  @Test
  fun `terminal shows practice auto trade guard banner and strategy studio shows adaptive health badges`() {
    composeTestRule.setContent {
      IQTradingTheme {
        AppNavigation()
      }
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("auth_quick_demo_button").performScrollTo().performClick()
    composeTestRule.waitUntil(timeoutMillis = 5_000L) {
      composeTestRule.onAllNodesWithTag("terminal_lazy_column").fetchSemanticsNodes().isNotEmpty()
    }

    composeTestRule.onNodeWithTag("terminal_lazy_column")
      .performScrollToNode(hasTestTag("terminal_execution_card"))
    composeTestRule.onNodeWithTag("auto_trade_guard_banner").performScrollTo().assertExists()
    composeTestRule.onNodeWithText("SIM/PRACTICE LOCK").assertExists()

    composeTestRule.onNodeWithTag("auto_trade_switch").performScrollTo().performClick()
    composeTestRule.waitUntil(timeoutMillis = 5_000L) {
      composeTestRule.onAllNodesWithTag("confirm_auto_trade_button").fetchSemanticsNodes().isNotEmpty()
    }
    composeTestRule.onNodeWithTag("confirm_auto_trade_button").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("auto_trade_guard_banner").assertExists()

    composeTestRule.onNodeWithTag("nav_strategy").performClick()
    composeTestRule.waitUntil(timeoutMillis = 5_000L) {
      composeTestRule.onAllNodesWithTag("ai_strategy_selector_card").fetchSemanticsNodes().isNotEmpty()
    }
    composeTestRule.onNodeWithTag("ai_strategy_selector_card").assertExists()
    composeTestRule.waitUntil(timeoutMillis = 5_000L) {
      composeTestRule.onAllNodesWithTag("strategy_health_ema_trend_following").fetchSemanticsNodes().isNotEmpty()
    }
    composeTestRule.onNodeWithTag("strategy_health_ema_trend_following").assertExists()
  }

  @Test
  fun `terminal risk settings card configures daily loss and max drawdown for practice auto trade`() {
    composeTestRule.setContent {
      IQTradingTheme {
        AppNavigation()
      }
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("auth_quick_demo_button").performScrollTo().performClick()
    composeTestRule.waitUntil(timeoutMillis = 5_000L) {
      composeTestRule.onAllNodesWithTag("terminal_lazy_column").fetchSemanticsNodes().isNotEmpty()
    }

    composeTestRule.onNodeWithTag("terminal_lazy_column")
      .performScrollToNode(hasTestTag("terminal_risk_settings_card"))
    composeTestRule.onNodeWithTag("terminal_risk_settings_card").assertExists()
    composeTestRule.onNodeWithText("Risk Settings").assertExists()

    composeTestRule.onNodeWithTag("terminal_lazy_column")
      .performScrollToNode(hasTestTag("risk_daily_loss_input"))
    composeTestRule.onNodeWithTag("risk_daily_loss_input").performTextReplacement("180")
    composeTestRule.onNodeWithTag("risk_max_drawdown_input").performTextReplacement("260")
    composeTestRule.onNodeWithTag("save_terminal_risk_settings_button").performScrollTo().performClick()
    composeTestRule.waitForIdle()

    composeTestRule.waitUntil(timeoutMillis = 8_000L) {
      org.robolectric.shadows.ShadowLooper.shadowMainLooper()
        .idleFor(200, java.util.concurrent.TimeUnit.MILLISECONDS)
      composeTestRule.onAllNodesWithTag("risk_settings_saved_banner").fetchSemanticsNodes().isNotEmpty()
    }
    composeTestRule.onNodeWithTag("terminal_lazy_column")
      .performScrollToNode(hasTestTag("terminal_risk_settings_card"))
    composeTestRule.onNodeWithTag("risk_settings_saved_banner").assertExists()
    composeTestRule.waitUntil(timeoutMillis = 5_000L) {
      org.robolectric.shadows.ShadowLooper.shadowMainLooper()
        .idleFor(200, java.util.concurrent.TimeUnit.MILLISECONDS)
      composeTestRule.onAllNodesWithText("$0.00 / $180.00").fetchSemanticsNodes().isNotEmpty()
    }
    composeTestRule.onNodeWithText("$0.00 / $180.00").assertExists()
    composeTestRule.onNodeWithText("$0.00 / $260.00").assertExists()
  }

  @Test
  fun `terminal auto trade telemetry card navigates to pre-filtered pnl regime analytics`() {
    composeTestRule.setContent {
      IQTradingTheme {
        AppNavigation()
      }
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("auth_quick_demo_button").performScrollTo().performClick()
    composeTestRule.waitUntil(timeoutMillis = 5_000L) {
      composeTestRule.onAllNodesWithTag("terminal_lazy_column").fetchSemanticsNodes().isNotEmpty()
    }

    composeTestRule.onNodeWithTag("terminal_lazy_column")
      .performScrollToNode(hasTestTag("terminal_auto_trade_telemetry_card"))
    composeTestRule.onNodeWithTag("terminal_auto_trade_telemetry_card").assertExists()
    composeTestRule.onNodeWithText("Auto-Trade Regime Telemetry").assertExists()

    composeTestRule.onNodeWithTag("view_auto_pnl_analytics_button").performScrollTo().performClick()
    composeTestRule.waitUntil(timeoutMillis = 5_000L) {
      org.robolectric.shadows.ShadowLooper.shadowMainLooper()
        .idleFor(200, java.util.concurrent.TimeUnit.MILLISECONDS)
      composeTestRule.onAllNodesWithTag("pnl_lazy_column").fetchSemanticsNodes().isNotEmpty()
    }
    composeTestRule.onNodeWithTag("pnl_lazy_column")
      .performScrollToNode(hasTestTag("performance_analytics_panel"))
    composeTestRule.onNodeWithTag("analytics_origin_auto_practice").performScrollTo().assertExists()
    composeTestRule.onNodeWithTag("analytics_breakdown_tab_regime").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("pnl_lazy_column")
      .performScrollToNode(hasTestTag("journal_origin_auto_practice"))
    composeTestRule.onNodeWithTag("journal_origin_auto_practice").performScrollTo().assertExists()
  }
}
