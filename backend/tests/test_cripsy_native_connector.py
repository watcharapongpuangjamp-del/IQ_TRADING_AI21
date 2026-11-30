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
        self.assertNotIn("DEMO_ORDERS", connector.get_capabilities())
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

    def test_order_submission_is_disabled_in_phase_a(self):
        connector = CripsyPracticeConnector("practice@example.com", "secret")
        with self.assertRaises(PermissionError):
            asyncio.run(connector.submit_order("EURUSD", "1m", "CALL", 1.0, 60))


if __name__ == "__main__":
    unittest.main()
