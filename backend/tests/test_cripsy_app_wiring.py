import unittest
from unittest.mock import AsyncMock, patch

from fastapi.testclient import TestClient
from starlette.websockets import WebSocketDisconnect

from app.config import Settings
from app.connectors.cripsy_native import CripsyPracticeConnector
from app.main import create_app


class CripsyAppWiringTests(unittest.TestCase):
    def test_cripsy_adapter_selects_native_practice_connector(self):
        settings = Settings(
            broker_adapter="cripsy",
            iqoption_email="practice@example.com",
            iqoption_password="practice-password",
            allow_live_trading=False,
            database_url="sqlite:///./test_cripsy_wiring.db",
        )
        app = create_app(custom_settings=settings)

        self.assertIsInstance(app.state.connector, CripsyPracticeConnector)
        self.assertFalse(app.state.connector.live_authorized)
        self.assertFalse(settings.allow_live_trading)
        self.assertFalse(app.state.connector.connected)

    def test_cripsy_market_websocket_emits_native_practice_ticks_only(self):
        settings = Settings(
            broker_adapter="cripsy",
            iqoption_email="practice@example.com",
            iqoption_password="practice-password",
            allow_live_trading=False,
            api_bearer_token="",
            database_url="sqlite:///./test_cripsy_ws.db",
        )
        app = create_app(custom_settings=settings)
        connector = app.state.connector
        connector._connected = True

        async def no_op_connect():
            connector._connected = True
            return True

        native_tick = {
            "price": 1.12345,
            "bid": 1.12340,
            "ask": 1.12350,
            "at_ms": 1_700_000_000_123,
        }
        with (
            patch.object(connector, "connect", new=AsyncMock(side_effect=no_op_connect)),
            patch.object(connector, "disconnect", new=AsyncMock()),
            patch.object(connector, "get_balance_snapshot", new=AsyncMock(return_value={
                "connected": True, "account_type": "PRACTICE", "balance": 10000.0,
                "currency": "USD", "balance_id": 123, "source": "CRIPSY_NATIVE",
            })),
            patch.object(connector, "get_assets", new=AsyncMock(return_value=[{
                "symbol": "EURUSD-OTC", "name": "EUR/USD OTC", "class": "Forex",
                "opcode": 101, "status": "Open", "payout_percent": 87.0,
            }])),
            patch.object(connector, "get_ticks", new=AsyncMock(side_effect=[[native_tick], WebSocketDisconnect(code=1000)])),
        ):
            with TestClient(app) as client:
                with client.websocket_connect("/ws/market/EURUSD-OTC?timeframe=1m") as websocket:
                    payload = websocket.receive_json()

        self.assertEqual(payload["type"], "cripsy_tick")
        self.assertEqual(payload["source"], "CRIPSY_NATIVE")
        self.assertEqual(payload["account_type"], "PRACTICE")
        self.assertEqual(payload["instrument"], "EURUSD-OTC")
        self.assertEqual(payload["tick"], native_tick)
        self.assertNotIn("candle", payload)
        self.assertNotIn("payout_rate", payload)

    def test_unknown_adapter_still_defaults_to_simulation(self):
        settings = Settings(broker_adapter="unknown-adapter", allow_live_trading=False)
        app = create_app(custom_settings=settings)

        self.assertEqual(app.state.connector.name, "Local Simulation Engine")


if __name__ == "__main__":
    unittest.main()
