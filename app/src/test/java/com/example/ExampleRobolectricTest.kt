package com.example

import android.content.Context
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.example.ui.AppNavigation
import com.example.ui.theme.IQTradingTheme
import org.junit.Assert.assertEquals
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
    composeTestRule.onNodeWithTag("sign_out_button").assertExists()
  }
}
