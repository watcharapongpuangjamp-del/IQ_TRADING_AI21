package com.example

import com.example.data.remote.PaperPerformanceDashboardDto
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class PaperPerformanceDtoTest {
    private val adapter = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()
        .adapter(PaperPerformanceDashboardDto::class.java)

    @Test
    fun parsesPaperDashboardAndNestedBreakdowns() {
        val json = """
            {
              "generated_at": "2026-12-04T10:00:00+00:00",
              "source": "LOCAL_SQLITE_PAPER_LEDGER",
              "is_broker_data": false,
              "summary": {
                "trades": 3,
                "settled": 2,
                "open_trades": 1,
                "wins": 1,
                "losses": 1,
                "draws": 0,
                "win_rate": 0.5,
                "net_pnl": "2.5",
                "profit_factor": 1.5,
                "profit_factor_unbounded": false,
                "max_drawdown": "10",
                "expectancy_per_settled_trade": "1.25"
              },
              "breakdowns": {
                "model_id": {
                  "champion-v1": {
                    "trades": 2,
                    "settled": 2,
                    "wins": 1,
                    "losses": 1,
                    "win_rate": 0.5,
                    "net_pnl": "2.5",
                    "profit_factor": 1.5
                  }
                },
                "timeframe_seconds": {
                  "60": {
                    "trades": 3,
                    "settled": 2,
                    "open_trades": 1
                  }
                }
              },
              "recent_trades": [{
                "trade_id": "paper-001",
                "provider": "practice-paper",
                "asset_id": "EURUSD",
                "timeframe_seconds": 60,
                "direction": "CALL",
                "model_id": "champion-v1",
                "strategy_id": "trend",
                "stake": "10",
                "payout_percent": "80",
                "entry_price": "1.1",
                "opened_at": "2026-12-04T09:00:00+00:00",
                "expires_at": "2026-12-04T09:01:00+00:00",
                "status": "SETTLED",
                "exit_price": "1.101",
                "settled_at": "2026-12-04T09:01:00+00:00",
                "outcome": "WIN",
                "pnl": "8"
              }],
              "limitations": ["Simulated outcomes only"]
            }
        """.trimIndent()

        val report = requireNotNull(adapter.fromJson(json))
        assertEquals("LOCAL_SQLITE_PAPER_LEDGER", report.source)
        assertEquals("2026-12-04T10:00:00+00:00", report.generated_at)
        assertFalse(report.is_broker_data)
        assertEquals(0.5, report.summary.win_rate, 0.000001)
        assertEquals(1.5, report.breakdowns["model_id"]?.get("champion-v1")?.profit_factor!!, 0.000001)
        assertEquals("paper-001", report.recent_trades.single().trade_id)
        assertEquals("WIN", report.recent_trades.single().outcome)
    }

    @Test
    fun acceptsUnboundedProfitFactorAsNullWithExplicitFlag() {
        val json = """
            {
              "summary": {
                "profit_factor": null,
                "profit_factor_unbounded": true
              }
            }
        """.trimIndent()
        val report = requireNotNull(adapter.fromJson(json))
        assertNull(report.summary.profit_factor)
        assertEquals(true, report.summary.profit_factor_unbounded)
    }
}
