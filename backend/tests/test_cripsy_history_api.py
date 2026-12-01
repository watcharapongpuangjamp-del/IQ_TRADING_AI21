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
            "Broker closed-position history query failed.",
        )
        self.assertNotIn("private upstream diagnostic", response.text)


    def test_capture_endpoint_persists_practice_payload_locally(self):
        app, connector = self.make_app()
        payload = {
            "account_type": "PRACTICE", "history_supported": True, "read_only": True,
            "records": [{"id": "p-1", "symbol": "EURUSD-OTC"}],
            "schema_profile": {"fields": [{"path": "id", "types": {"string": 1}}]},
        }
        with (
            patch.object(connector, "connect", new=AsyncMock(return_value=True)),
            patch.object(connector, "disconnect", new=AsyncMock()),
            patch.object(connector, "get_closed_position_history", new=AsyncMock(return_value=payload)),
            TestClient(app) as client,
        ):
            response = client.post(
                "/api/v1/market/closed-position-history/captures?limit=10&offset=0",
                headers={"Authorization": "Bearer test-api-token"},
            )
        self.assertEqual(response.status_code, 200)
        self.assertEqual(response.json()["account_type"], "PRACTICE")
        self.assertEqual(response.json()["record_count"], 1)

    def test_capture_endpoint_rejects_real_account_payload(self):
        app, connector = self.make_app()
        payload = {
            "account_type": "REAL", "history_supported": True, "read_only": True,
            "records": [{"id": "real-1"}], "schema_profile": {"fields": []},
        }
        with (
            patch.object(connector, "connect", new=AsyncMock(return_value=True)),
            patch.object(connector, "disconnect", new=AsyncMock()),
            patch.object(connector, "get_closed_position_history", new=AsyncMock(return_value=payload)),
            TestClient(app) as client,
        ):
            response = client.post(
                "/api/v1/market/closed-position-history/captures",
                headers={"Authorization": "Bearer test-api-token"},
            )
        self.assertEqual(response.status_code, 403)

    def test_capture_inspector_and_exports(self):
        app, connector = self.make_app()
        payload = {
            "account_type": "PRACTICE", "history_supported": True, "read_only": True,
            "records": [{"id": "p-1", "symbol": "EURUSD-OTC", "extra": {"x": 1}}],
            "schema_profile": {
                "fields": [{"path": "id", "types": {"string": 1}}],
                "candidate_identifier_fields": ["id"],
                "candidate_open_time_fields": [],
                "candidate_expiry_fields": [],
                "candidate_settlement_fields": [],
            },
        }
        with (
            patch.object(connector, "connect", new=AsyncMock(return_value=True)),
            patch.object(connector, "disconnect", new=AsyncMock()),
            patch.object(connector, "get_closed_position_history", new=AsyncMock(return_value=payload)),
            TestClient(app) as client,
        ):
            headers = {"Authorization": "Bearer test-api-token"}
            created = client.post("/api/v1/market/closed-position-history/captures", headers=headers)
            capture_id = created.json()["capture_id"]
            inspected = client.get(f"/api/v1/market/closed-position-history/captures/{capture_id}/inspect", headers=headers)
            exported_json = client.get(f"/api/v1/market/closed-position-history/captures/{capture_id}/export?format=json", headers=headers)
            exported_csv = client.get(f"/api/v1/market/closed-position-history/captures/{capture_id}/export?format=csv", headers=headers)
        self.assertEqual(inspected.status_code, 200)
        self.assertEqual(inspected.json()["candidate_identifier_fields"], ["id"])
        self.assertFalse(inspected.json()["schema_verified"])
        self.assertEqual(exported_json.status_code, 200)
        self.assertIn('"id": "p-1"', exported_json.text)
        self.assertEqual(exported_csv.status_code, 200)
        self.assertIn("EURUSD-OTC", exported_csv.text)

    def test_capture_endpoints_require_bearer_token(self):
        app, connector = self.make_app()
        with TestClient(app) as client:
            response = client.post("/api/v1/market/closed-position-history/captures")
        self.assertEqual(response.status_code, 401)



    def test_workflow_endpoint_requires_bearer_token(self):
        app, connector = self.make_app()
        with TestClient(app) as client:
            response = client.post(
                "/api/v1/market/closed-position-history/captures/phc_missing/workflow?evidence_id=hme_missing"
            )
        self.assertEqual(response.status_code, 401)

    def test_workflow_endpoint_returns_404_for_unknown_capture(self):
        app, connector = self.make_app()
        with (
            patch.object(connector, "connect", new=AsyncMock(return_value=True)),
            patch.object(connector, "disconnect", new=AsyncMock()),
            TestClient(app) as client,
        ):
            response = client.post(
                "/api/v1/market/closed-position-history/captures/phc_missing/workflow?evidence_id=hme_missing",
                headers={"Authorization": "Bearer test-api-token"},
            )
        self.assertEqual(response.status_code, 404)


    def test_workflow_audit_endpoint_requires_bearer_token(self):
        app, connector = self.make_app()
        with TestClient(app) as client:
            response = client.get("/api/v1/market/closed-position-history/workflows/hrb_missing/audit")
        self.assertEqual(response.status_code, 401)

    def test_workflow_audit_endpoint_returns_empty_for_unknown_batch(self):
        app, connector = self.make_app()
        with (
            patch.object(connector, "connect", new=AsyncMock(return_value=True)),
            patch.object(connector, "disconnect", new=AsyncMock()),
            TestClient(app) as client,
        ):
            response = client.get(
                "/api/v1/market/closed-position-history/workflows/hrb_missing/audit",
                headers={"Authorization": "Bearer test-api-token"},
            )
        self.assertEqual(response.status_code, 200)
        self.assertEqual(response.json(), [])



    def test_pagination_audit_endpoint_requires_bearer_token(self):
        app, connector = self.make_app()
        with TestClient(app) as client:
            response = client.post(
                "/api/v1/market/closed-position-history/pagination-audit?evidence_id=hme_missing",
                json={"capture_ids": ["phc_missing"]},
            )
        self.assertEqual(response.status_code, 401)

    def test_pagination_audit_endpoint_rejects_empty_capture_list(self):
        app, connector = self.make_app()
        with (
            patch.object(connector, "connect", new=AsyncMock(return_value=True)),
            patch.object(connector, "disconnect", new=AsyncMock()),
            TestClient(app) as client,
        ):
            response = client.post(
                "/api/v1/market/closed-position-history/pagination-audit?evidence_id=hme_missing",
                json={"capture_ids": []},
                headers={"Authorization": "Bearer test-api-token"},
            )
        self.assertEqual(response.status_code, 400)



    def test_incremental_sync_plan_requires_bearer_token(self):
        app, connector = self.make_app()
        with TestClient(app) as client:
            response = client.get("/api/v1/market/closed-position-history/sync-plan")
        self.assertEqual(response.status_code, 401)

    def test_incremental_sync_plan_returns_overlapping_offsets(self):
        app, connector = self.make_app()
        with (
            patch.object(connector, "connect", new=AsyncMock(return_value=True)),
            patch.object(connector, "disconnect", new=AsyncMock()),
            TestClient(app) as client,
        ):
            response = client.get(
                "/api/v1/market/closed-position-history/sync-plan?page_limit=25&max_pages=3",
                headers={"Authorization": "Bearer test-api-token"},
            )
        self.assertEqual(response.status_code, 200)
        self.assertEqual(response.json()["offsets"], [0, 25, 50])
        self.assertEqual(response.json()["strategy"], "OVERLAPPING_HEAD_SCAN")

    def test_sync_checkpoint_requires_bearer_token(self):
        app, connector = self.make_app()
        with TestClient(app) as client:
            response = client.post(
                "/api/v1/market/closed-position-history/sync-checkpoint?evidence_id=hme_missing",
                json={"capture_ids": ["phc_missing"]},
            )
        self.assertEqual(response.status_code, 401)



    def test_sync_run_requires_bearer_token(self):
        app, connector = self.make_app()
        with TestClient(app) as client:
            response = client.post(
                "/api/v1/market/closed-position-history/sync-run?evidence_id=hme_missing"
            )
        self.assertEqual(response.status_code, 401)

    def test_sync_run_rejects_invalid_instrument_before_broker_call(self):
        app, connector = self.make_app()
        with (
            patch.object(connector, "get_closed_position_history", new=AsyncMock()) as history,
            patch.object(connector, "connect", new=AsyncMock(return_value=True)),
            patch.object(connector, "disconnect", new=AsyncMock()),
            TestClient(app) as client,
        ):
            response = client.post(
                "/api/v1/market/closed-position-history/sync-run?evidence_id=hme_missing&instrument=bad%20symbol",
                headers={"Authorization": "Bearer test-api-token"},
            )
        self.assertEqual(response.status_code, 400)
        history.assert_not_awaited()

    def test_sync_run_requires_approved_mapping_evidence(self):
        app, connector = self.make_app()
        with (
            patch.object(connector, "connect", new=AsyncMock(return_value=True)),
            patch.object(connector, "disconnect", new=AsyncMock()),
            patch.object(connector, "get_closed_position_history", new=AsyncMock()) as history,
            TestClient(app) as client,
        ):
            response = client.post(
                "/api/v1/market/closed-position-history/sync-run?evidence_id=hme_missing",
                headers={"Authorization": "Bearer test-api-token"},
            )
        self.assertEqual(response.status_code, 404)
        history.assert_not_awaited()



    def test_sync_job_enqueue_requires_bearer_token(self):
        app, connector = self.make_app()
        with TestClient(app) as client:
            response = client.post(
                "/api/v1/market/closed-position-history/sync-jobs?evidence_id=hme_missing"
            )
        self.assertEqual(response.status_code, 401)

    def test_sync_job_enqueue_rejects_missing_evidence_without_history_call(self):
        app, connector = self.make_app()
        with (
            patch.object(connector, "connect", new=AsyncMock(return_value=True)),
            patch.object(connector, "disconnect", new=AsyncMock()),
            patch.object(connector, "get_closed_position_history", new=AsyncMock()) as history,
            TestClient(app) as client,
        ):
            response = client.post(
                "/api/v1/market/closed-position-history/sync-jobs?evidence_id=hme_missing",
                headers={"Authorization": "Bearer test-api-token"},
            )
        self.assertEqual(response.status_code, 404)
        history.assert_not_awaited()

    def test_sync_job_status_requires_bearer_token(self):
        app, connector = self.make_app()
        with TestClient(app) as client:
            response = client.get("/api/v1/market/closed-position-history/sync-jobs/phsj_missing")
        self.assertEqual(response.status_code, 401)



    def test_sync_job_enqueue_mutex_is_initialized(self):
        from app.database import SessionLocal
        from app.models import PracticeHistorySyncQueueLockModel

        app, connector = self.make_app()
        with TestClient(app):
            db = SessionLocal()
            try:
                lock = db.get(PracticeHistorySyncQueueLockModel, 1)
                self.assertIsNotNone(lock)
                self.assertEqual(lock.lock_version, 0)
            finally:
                db.close()


if __name__ == "__main__":
    unittest.main()
