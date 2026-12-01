import unittest
from unittest.mock import AsyncMock, patch

from fastapi.testclient import TestClient

from app.config import Settings
from app.connectors.cripsy_native import CripsyPracticeConnector
from app.main import create_app


class CripsyHistoryApiTests(unittest.TestCase):
    def make_app(self, *, adapter="cripsy", connected=True):
        settings = Settings(
            broker_adapter=adapter,
            iqoption_email="practice@example.test",
            iqoption_password="not-used",
            api_bearer_token="test-api-token",
            app_env="test",
            allow_live_trading=False,
            database_url="sqlite:///./test_cripsy_history_api.db",
        )
        app = create_app(custom_settings=settings)
        connector = app.state.connector
        if isinstance(connector, CripsyPracticeConnector):
            connector._connected = connected
        return app, connector

    def test_history_endpoint_requires_bearer_token(self):
        app, connector = self.make_app()
        with (
            patch.object(connector, "connect", new=AsyncMock(return_value=True)),
            patch.object(connector, "disconnect", new=AsyncMock()),
            TestClient(app) as client,
        ):
            response = client.get("/api/v1/market/closed-position-history")
        self.assertEqual(response.status_code, 401)

    def test_history_endpoint_rejects_non_cripsy_connector(self):
        app, connector = self.make_app(adapter="simulation")
        with TestClient(app) as client:
            response = client.get(
                "/api/v1/market/closed-position-history",
                headers={"Authorization": "Bearer test-api-token"},
            )
        self.assertEqual(response.status_code, 409)

    def test_history_endpoint_rejects_disconnected_practice_connector(self):
        app, connector = self.make_app(connected=False)
        with (
            patch.object(connector, "connect", new=AsyncMock(return_value=False)),
            patch.object(connector, "disconnect", new=AsyncMock()),
            TestClient(app) as client,
        ):
            response = client.get(
                "/api/v1/market/closed-position-history",
                headers={"Authorization": "Bearer test-api-token"},
            )
        self.assertEqual(response.status_code, 503)

    def test_history_endpoint_returns_read_only_practice_history(self):
        app, connector = self.make_app()
        payload = {
            "connected": True,
            "account_type": "PRACTICE",
            "history_supported": True,
            "records": [{"id": "practice-order-1", "symbol": "EURUSD-OTC"}],
            "schema_profile": {"record_count": 1},
            "schema_verified": False,
            "expiry_confirmation_available": False,
            "read_only": True,
        }
        with (
            patch.object(connector, "connect", new=AsyncMock(return_value=True)),
            patch.object(connector, "disconnect", new=AsyncMock()),
            patch.object(connector, "get_closed_position_history", new=AsyncMock(return_value=payload)) as history,
            TestClient(app) as client,
        ):
            response = client.get(
                "/api/v1/market/closed-position-history?limit=25&offset=10&instrument=EURUSD-OTC",
                headers={"Authorization": "Bearer test-api-token"},
            )
        self.assertEqual(response.status_code, 200)
        self.assertEqual(response.json(), payload)
        history.assert_awaited_once_with(25, 10, "EURUSD-OTC")

    def test_history_endpoint_rejects_invalid_instrument(self):
        app, connector = self.make_app()
        with (
            patch.object(connector, "connect", new=AsyncMock(return_value=True)),
            patch.object(connector, "disconnect", new=AsyncMock()),
            TestClient(app) as client,
        ):
            response = client.get(
                "/api/v1/market/closed-position-history?instrument=bad%20symbol",
                headers={"Authorization": "Bearer test-api-token"},
            )
        self.assertEqual(response.status_code, 400)



    def test_history_endpoint_rejects_out_of_range_pagination(self):
        app, connector = self.make_app()
        with (
            patch.object(connector, "connect", new=AsyncMock(return_value=True)),
            patch.object(connector, "disconnect", new=AsyncMock()),
            TestClient(app) as client,
        ):
            response = client.get(
                "/api/v1/market/closed-position-history?limit=101",
                headers={"Authorization": "Bearer test-api-token"},
            )
        self.assertEqual(response.status_code, 422)

    def test_history_endpoint_hides_upstream_exception_details(self):
        app, connector = self.make_app()
        with (
            patch.object(connector, "connect", new=AsyncMock(return_value=True)),
            patch.object(connector, "disconnect", new=AsyncMock()),
            patch.object(
                connector,
                "get_closed_position_history",
                new=AsyncMock(side_effect=RuntimeError("private upstream diagnostic")),
            ),
            TestClient(app) as client,
        ):
            response = client.get(
                "/api/v1/market/closed-position-history",
                headers={"Authorization": "Bearer test-api-token"},
            )
        self.assertEqual(response.status_code, 502)
        self.assertEqual(
            response.json()["detail"],
            "Cripsy closed-position history query failed.",
        )
        self.assertNotIn("private upstream diagnostic", response.text)


if __name__ == "__main__":
    unittest.main()
