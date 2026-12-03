package com.example.terminal

import com.example.model.Timeframe
import com.example.model.TradeDirection
import com.example.viewmodel.TerminalUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalCommandDispatcherTest {
    private fun execute(
        command: String,
        state: TerminalUiState = TerminalUiState(),
        selected: MutableList<String> = mutableListOf(),
        timeframes: MutableList<Timeframe> = mutableListOf(),
        trades: MutableList<TradeDirection?> = mutableListOf(),
        stops: MutableList<Boolean> = mutableListOf(),
        autos: MutableList<Boolean> = mutableListOf()
    ): String = TerminalCommandDispatcher.execute(
        raw = command,
        state = state,
        onSelectInstrument = { selected.add(it) },
        onSelectTimeframe = { timeframes.add(it) },
        onManualTrade = { trades.add(it) },
        onEmergencyStop = { stops.add(true) },
        onReconcileOrders = { },
        onToggleAutoTrade = { autos.add(it) },
        emergencyStopped = false
    )

    @Test
    fun helpReturnsAllowListedCommands() {
        assertTrue(execute("help").contains("REAL account"))
    }

    @Test
    fun marketSelectUsesSupportedInstrumentOnly() {
        val selected = mutableListOf<String>()
        assertTrue(execute("market select EURUSD", selected = selected).contains("EUR/USD"))
        assertEquals(listOf("EUR/USD"), selected)
        assertTrue(execute("market select UNKNOWN").contains("ไม่รองรับ"))
    }

    @Test
    fun timeframeCommandParsesSupportedFrames() {
        val selected = mutableListOf<Timeframe>()
        execute("timeframe M5", timeframes = selected)
        assertEquals(listOf(Timeframe.M5), selected)
    }

    @Test
    fun verifiedPracticeSessionStillBlocksOrdersWhileGatewayIsReadOnly() {
        val trades = mutableListOf<TradeDirection?>()
        val state = TerminalUiState(accountMode = "PRACTICE", sessionVerified = true)
        val response = execute("trade buy EUR/USD", state, trades = trades)
        assertTrue(response.contains("READ ONLY"))
        assertTrue(trades.isEmpty())
    }

    @Test
    fun practiceAutoTradingIsBlockedWhileGatewayIsReadOnly() {
        val autos = mutableListOf<Boolean>()
        val state = TerminalUiState(accountMode = "PRACTICE", sessionVerified = true)
        val response = execute("auto on", state, autos = autos)
        assertTrue(response.contains("READ ONLY"))
        assertTrue(autos.isEmpty())
    }

    @Test
    fun tradeRejectsMarketThatHasNotBeenActivated() {
        val trades = mutableListOf<TradeDirection?>()
        val selected = mutableListOf<String>()
        val response = TerminalCommandDispatcher.execute(
            raw = "trade buy BTC/USD",
            state = TerminalUiState(accountMode = "SIMULATION", selectedInstrument = "EUR/USD"),
            onSelectInstrument = { selected.add(it) },
            onSelectTimeframe = { },
            onManualTrade = { trades.add(it) },
            onEmergencyStop = { },
            onReconcileOrders = { },
            onToggleAutoTrade = { },
            emergencyStopped = false
        )
        assertTrue(response.contains("market select BTC/USD"))
        assertTrue(selected.isEmpty())
        assertTrue(trades.isEmpty())
    }

    @Test
    fun unverifiedPracticeSessionBlocksTrade() {
        val trades = mutableListOf<TradeDirection?>()
        val state = TerminalUiState(accountMode = "PRACTICE", sessionVerified = false)
        assertTrue(execute("trade buy", state, trades = trades).contains("BLOCKED"))
        assertTrue(trades.isEmpty())
    }

    @Test
    fun realAccountIsAlwaysBlocked() {
        val trades = mutableListOf<TradeDirection?>()
        val state = TerminalUiState(accountMode = "REAL", realAccountLocked = true)
        assertTrue(execute("trade sell", state, trades = trades).contains("REAL"))
        assertTrue(trades.isEmpty())
    }

    @Test
    fun arbitraryShellCommandsAreRejected() {
        assertTrue(execute("rm -rf /").contains("ไม่รู้จักคำสั่ง"))
    }

    @Test
    fun riskStopInvokesEmergencyStopCallback() {
        val stops = mutableListOf<Boolean>()
        execute("risk stop", stops = stops)
        assertEquals(listOf(true), stops)
    }
}
