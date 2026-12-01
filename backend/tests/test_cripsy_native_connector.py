import asyncio
import sys
import types
import unittest
from unittest.mock import patch

from app.connectors.cripsy_native import CripsyPracticeConnector


class FakeClient:
    def __init__(self, account_type="Practice"):
        self.account_type = account_type
        self.closed = False

    def is_connected(self):
        return True

    def session(self):
        return {"account_type": self.account_type}

    def balance(self):
        return {"account_type": self.account_type, "amount": 1234.5, "currency": "USD", "balance_id": 42}

    def candles(self, symbol, interval=60, count=100):
        return [
            {"from": 1_700_000_000 + i * interval, "to": 1_700_000_000 + (i + 1) * interval,
             "open": 1.1, "high": 1.2, "low": 1.0, "close": 1.15, "volume": 10.0}
            for i in range(count)
        ]

    def assets(self):
        return [{
            "symbol": "EURUSD-OTC", "name": "EUR/USD OTC", "class": "Forex",
            "opcode": 101, "status": "Open", "payout_percent": 87.0,
            "sector": "forex", "schedule": None, "extras": None,
        }]

    def asset_status(self, symbol):
        return "Open"

    def payout(self, symbol, seconds=60):
        return {
            "symbol": symbol, "expiration_seconds": seconds, "profit_percent": 87.0,
            "is_spot": False, "strike": None, "closed": False,
        }

    def ticks(self, symbol, seconds=2.0):
        return [{"price": 1.12345, "bid": 1.1234, "ask": 1.1235, "at_ms": 1_700_000_000_123}]

    def buy(self, symbol, amount, direction, minutes):
        self.last_buy = (symbol, amount, direction, minutes)
        return "broker-order-123"

    def result(self, order_id):
        # Cache-only API; intentionally remains Pending in the event-stream test.
        return getattr(self, "cached_order_result", "Pending")

    def wait_result(self, order_id, timeout_secs=120.0):
        self.last_wait_result = (order_id, timeout_secs)
        return getattr(self, "order_result", "Pending")

    def close(self):
        self.closed = True


class CripsyPracticeConnectorTests(unittest.TestCase):
    def setUp(self):
        self.client = FakeClient()
        module = types.SimpleNamespace(Client=types.SimpleNamespace(
            connect_iqoption=lambda email, password, practice=True: self.client
        ))
        self.module_patch = patch.dict(sys.modules, {"cripsy_binary_api": module})
        self.module_patch.start()

    def tearDown(self):
        self.module_patch.stop()

    def test_connect_requires_practice_and_reads_real_balance_payload(self):
        connector = CripsyPracticeConnector("practice@example.com", "secret")
        self.assertTrue(asyncio.run(connector.connect()))
        self.assertTrue(connector.connected)
        self.assertFalse(connector.live_authorized)
        self.assertIn("DEMO_ORDERS", connector.get_capabilities())
        self.assertEqual(asyncio.run(connector.get_balance()), 1234.5)
        asyncio.run(connector.disconnect())
        self.assertTrue(self.client.closed)
        self.assertFalse(connector.connected)

    def test_rejects_real_account_and_closes_client(self):
        self.client.account_type = "Real"
        connector = CripsyPracticeConnector("practice@example.com", "secret")
        with self.assertRaises(PermissionError):
            asyncio.run(connector.connect())
        self.assertFalse(connector.connected)
        self.assertTrue(self.client.closed)

    def test_balance_snapshot_returns_verified_practice_metadata(self):
        connector = CripsyPracticeConnector("practice@example.com", "secret")
        asyncio.run(connector.connect())
        snapshot = asyncio.run(connector.get_balance_snapshot())
        self.assertEqual(snapshot, {
            "connected": True,
            "account_type": "PRACTICE",
            "balance": 1234.5,
            "currency": "USD",
            "balance_id": 42,
            "source": "CRIPSY_NATIVE",
        })
        asyncio.run(connector.disconnect())

    def test_balance_snapshot_fails_closed_if_session_changes_from_practice(self):
        connector = CripsyPracticeConnector("practice@example.com", "secret")
        asyncio.run(connector.connect())
        self.client.account_type = "Real"
        with self.assertRaises(PermissionError):
            asyncio.run(connector.get_balance_snapshot())
        self.assertFalse(connector.connected)
        asyncio.run(connector.disconnect())

    def test_asset_catalog_preserves_native_symbol_and_metadata(self):
        connector = CripsyPracticeConnector("practice@example.com", "secret")
        asyncio.run(connector.connect())
        assets = asyncio.run(connector.get_assets())
        self.assertEqual(assets[0]["symbol"], "EURUSD-OTC")
        self.assertEqual(assets[0]["status"], "Open")
        self.assertEqual(assets[0]["payout_percent"], 87.0)
        asyncio.run(connector.disconnect())

    def test_market_data_calls_fail_closed_after_account_switch(self):
        connector = CripsyPracticeConnector("practice@example.com", "secret")
        asyncio.run(connector.connect())
        self.client.account_type = "Real"
        with self.assertRaises(PermissionError):
            asyncio.run(connector.get_assets())
        self.assertFalse(connector.connected)
        asyncio.run(connector.disconnect())

    def test_payout_is_returned_for_exact_symbol_and_expiry(self):
        connector = CripsyPracticeConnector("practice@example.com", "secret")
        asyncio.run(connector.connect())
        payout = asyncio.run(connector.get_payout("EURUSD-OTC", 60))
        self.assertEqual(payout["symbol"], "EURUSD-OTC")
        self.assertEqual(payout["expiration_seconds"], 60)
        self.assertEqual(payout["profit_percent"], 87.0)
        asyncio.run(connector.disconnect())

    def test_tick_stream_preserves_native_timestamp_and_bid_ask(self):
        connector = CripsyPracticeConnector("practice@example.com", "secret")
        asyncio.run(connector.connect())
        ticks = asyncio.run(connector.get_ticks("EURUSD-OTC", 1.0))
        self.assertEqual(ticks[0]["at_ms"], 1_700_000_000_123)
        self.assertEqual(ticks[0]["bid"], 1.1234)
        self.assertEqual(ticks[0]["ask"], 1.1235)
        asyncio.run(connector.disconnect())

    def test_candles_are_mapped_from_native_epoch_seconds_to_milliseconds(self):
        connector = CripsyPracticeConnector("practice@example.com", "secret")
        asyncio.run(connector.connect())
        candles = asyncio.run(connector.get_candles("EURUSD", "1m", 25))
        self.assertEqual(len(candles), 25)
        self.assertEqual(candles[0]["timestamp"], 1_700_000_000_000.0)
        self.assertEqual(candles[-1]["close"], 1.15)
        asyncio.run(connector.disconnect())

    def test_rejects_invalid_ohlc(self):
        connector = CripsyPracticeConnector("practice@example.com", "secret")
        asyncio.run(connector.connect())
        self.client.candles = lambda *args, **kwargs: [
            {"from": 1_700_000_000 + i * 60, "open": 1.1, "high": 0.9,
             "low": 1.0, "close": 1.15, "volume": 1.0}
            for i in range(25)
        ]
        with self.assertRaises(ValueError):
            asyncio.run(connector.get_candles("EURUSD", "1m", 25))
        asyncio.run(connector.disconnect())

    def test_bid_ask_market_data_is_not_fabricated_from_candle_close(self):
        connector = CripsyPracticeConnector("practice@example.com", "secret")
        with self.assertRaises(NotImplementedError):
            asyncio.run(connector.get_market_data("EURUSD"))

    def test_practice_classic_order_uses_native_buy_and_returns_pending_ack(self):
        connector = CripsyPracticeConnector("practice@example.com", "secret")
        asyncio.run(connector.connect())
        result = asyncio.run(connector.submit_order("EURUSD-OTC", "1m", "CALL", 1.0, 60, "corr-1"))
        self.assertEqual(self.client.last_buy, ("EURUSD-OTC", 1.0, "call", 1))
        self.assertEqual(result.lifecycle_state, "PENDING")
        self.assertEqual(result.broker_order_id, "broker-order-123")
        self.assertIn("broker-order-123", connector._orders)
        asyncio.run(connector.disconnect())

    def test_practice_order_rejects_account_switch_before_submission(self):
        connector = CripsyPracticeConnector("practice@example.com", "secret")
        asyncio.run(connector.connect())
        self.client.account_type = "Real"
        with self.assertRaises(PermissionError):
            asyncio.run(connector.submit_order("EURUSD-OTC", "1m", "CALL", 1.0, 60))
        self.assertFalse(hasattr(self.client, "last_buy"))
        asyncio.run(connector.disconnect())

    def test_restore_order_metadata_rejects_invalid_expiry(self):
        connector = CripsyPracticeConnector("practice@example.com", "secret")
        with self.assertRaisesRegex(ValueError, "expiry is invalid"):
            connector.restore_order_metadata(
                "broker-order-123", instrument="EURUSD-OTC", amount=5.0,
                direction="CALL", expiry_seconds=90, entry_price=1.15,
                payout_percent=87.0,
            )

    def test_practice_order_rejects_stake_above_verified_balance(self):
        connector = CripsyPracticeConnector("practice@example.com", "secret")
        asyncio.run(connector.connect())
        with self.assertRaisesRegex(ValueError, "exceeds.*Practice balance"):
            asyncio.run(connector.submit_order("EURUSD-OTC", "1m", "CALL", 1234.51, 60))
        self.assertFalse(hasattr(self.client, "last_buy"))
        asyncio.run(connector.disconnect())

    def test_practice_order_rejects_non_open_asset_and_invalid_expiry(self):
        connector = CripsyPracticeConnector("practice@example.com", "secret")
        asyncio.run(connector.connect())
        self.client.asset_status = lambda symbol: "Closed"
        with self.assertRaisesRegex(PermissionError, "market status is Closed"):
            asyncio.run(connector.submit_order("EURUSD-OTC", "1m", "CALL", 1.0, 60))
        # Re-open the live market status to isolate the invalid-expiry check.
        self.client.asset_status = lambda symbol: "Open"
        with self.assertRaises(ValueError):
            asyncio.run(connector.submit_order("EURUSD-OTC", "1m", "PUT", 1.0, 75))
        asyncio.run(connector.disconnect())

    def test_settlement_metadata_can_be_restored_after_connector_restart(self):
        first = CripsyPracticeConnector("practice@example.com", "secret")
        asyncio.run(first.connect())
        submitted = asyncio.run(first.submit_order("EURUSD-OTC", "1m", "CALL", 5.0, 60, "corr-restart"))
        self.assertEqual(submitted.payout_percent, 87.0)
        self.assertEqual(first._orders[submitted.broker_order_id]["expiry_seconds"], 60)
        asyncio.run(first.disconnect())

        # New connector instance simulates a backend process restart.
        restored = CripsyPracticeConnector("practice@example.com", "secret")
        asyncio.run(restored.connect())
        restored.restore_order_metadata(
            submitted.broker_order_id,
            instrument="EURUSD-OTC",
            amount=5.0,
            direction="CALL",
            expiry_seconds=60,
            entry_price=1.15,
            payout_percent=87.0,
            correlation_id="corr-restart",
        )
        self.client.order_result = "Win(0.87)"
        result = asyncio.run(restored.get_settlement_result(submitted.broker_order_id))
        self.assertEqual(result.settlement_outcome, "WON")
        self.assertEqual(result.pnl, 4.35)
        self.assertEqual(result.correlation_id, "corr-restart")
        asyncio.run(restored.disconnect())

    def test_settlement_waits_for_order_closed_event_instead_of_cache_only_result(self):
        connector = CripsyPracticeConnector("practice@example.com", "secret")
        asyncio.run(connector.connect())
        self.client.cached_order_result = "Pending"
        self.client.order_result = "Win(0.87)"
        connector.restore_order_metadata(
            "broker-order-123",
            instrument="EURUSD-OTC",
            amount=10.0,
            direction="CALL",
            expiry_seconds=60,
            entry_price=1.15,
            payout_percent=87.0,
        )

        result = asyncio.run(connector.get_settlement_result("broker-order-123"))

        self.assertEqual(result.lifecycle_state, "SETTLED")
        self.assertEqual(result.settlement_outcome, "WON")
        self.assertEqual(result.pnl, 8.7)
        self.assertEqual(self.client.last_wait_result[0], "broker-order-123")
        self.assertEqual(self.client.last_wait_result[1], 0.25)
        asyncio.run(connector.disconnect())

    def test_practice_settlement_uses_native_result_and_real_payout_metadata(self):
        connector = CripsyPracticeConnector("practice@example.com", "secret")
        asyncio.run(connector.connect())
        asyncio.run(connector.submit_order("EURUSD-OTC", "1m", "PUT", 2.0, 60))
        self.client.order_result = "Win(0.87)"
        result = asyncio.run(connector.get_settlement_result("broker-order-123"))
        self.assertEqual(result.lifecycle_state, "SETTLED")
        self.assertEqual(result.settlement_outcome, "WON")
        self.assertEqual(result.pnl, 1.74)
        self.assertEqual(result.exit_price, 0.0)

        # Rust enum Debug output may include a namespace and a decimal payout.
        self.client.order_result = "Result.Win(0.87)"
        result = asyncio.run(connector.get_settlement_result("broker-order-123"))
        self.assertEqual(result.settlement_outcome, "WON")

        self.client.order_result = "Loss(0.0)"
        result = asyncio.run(connector.get_settlement_result("broker-order-123"))
        self.assertEqual(result.settlement_outcome, "LOST")
        self.assertEqual(result.pnl, -2.0)
        asyncio.run(connector.disconnect())


if __name__ == "__main__":
    unittest.main()
