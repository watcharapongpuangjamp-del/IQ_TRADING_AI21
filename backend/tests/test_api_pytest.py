from datetime import datetime, timedelta
from pathlib import Path
import pytest
from fastapi.testclient import TestClient
from sqlalchemy import create_engine
from sqlalchemy.orm import sessionmaker

from app.config import Settings
from app.database import Base, get_db
from app.main import create_app, seed_initial_records


@pytest.fixture()
def client(tmp_path: Path):
    db_file = tmp_path / "test_iq_trading.db"
    test_engine = create_engine(f"sqlite:///{db_file}", connect_args={"check_same_thread": False}, future=True)
    TestingSessionLocal = sessionmaker(autocommit=False, autoflush=False, bind=test_engine)
    Base.metadata.create_all(bind=test_engine)

    with TestingSessionLocal() as db:
        seed_initial_records(db)

    settings = Settings(
        app_env="test",
        database_url=f"sqlite:///{db_file}",
        allow_live_trading=False,
        api_bearer_token="",
        model_artifacts_dir=str(tmp_path / "models"),
        hybrid_paper_database_path=str(tmp_path / "hybrid-paper.sqlite3"),
    )
    app = create_app(custom_settings=settings)

    def override_get_db():
        db = TestingSessionLocal()
        try:
            yield db
        finally:
            db.close()

    app.dependency_overrides[get_db] = override_get_db
    with TestClient(app) as test_client:
        yield test_client


@pytest.fixture()
def secured_client(tmp_path: Path):
    db_file = tmp_path / "test_secured.db"
    test_engine = create_engine(f"sqlite:///{db_file}", connect_args={"check_same_thread": False}, future=True)
    TestingSessionLocal = sessionmaker(autocommit=False, autoflush=False, bind=test_engine)
    Base.metadata.create_all(bind=test_engine)

    with TestingSessionLocal() as db:
        seed_initial_records(db)

    settings = Settings(
        app_env="production",
        database_url=f"sqlite:///{db_file}",
        allow_live_trading=False,
        api_bearer_token="test-secret-token-12345",
        model_artifacts_dir=str(tmp_path / "models"),
        hybrid_paper_database_path=str(tmp_path / "secured-hybrid-paper.sqlite3"),
    )
    app = create_app(custom_settings=settings)

    def override_get_db():
        db = TestingSessionLocal()
        try:
            yield db
        finally:
            db.close()

    app.dependency_overrides[get_db] = override_get_db
    with TestClient(app) as test_client:
        yield test_client


def test_health_endpoint_defaults_to_simulation(client: TestClient) -> None:
    res = client.get("/api/v1/health")
    assert res.status_code == 200
    data = res.json()
    assert data["status"] == "ok"
    assert data["connector"] == "simulation_connector"
    assert data["execution_mode"] == "SIMULATION"
    assert data["live_authorized"] is False


def test_iqoption_practice_login_requires_iqoption_adapter(client: TestClient) -> None:
    response = client.post(
        "/api/v1/iqoption/connect",
        json={"email": "practice@example.test", "password": "not-a-real-password"},
    )
    assert response.status_code == 409
    assert "broker_adapter" in response.json()["detail"]


def test_state_and_asset_catalog_separate_simulation_from_broker_account(client: TestClient) -> None:
    state = client.get("/api/v1/state")
    assert state.status_code == 200
    payload = state.json()
    assert payload["execution_mode"] == "SIMULATION"
    assert payload["account_mode"] == "SIMULATION"
    assert payload["account_display_label"] == "Simulation"
    assert payload["real_account_locked"] is True
    assert payload["live_authorized"] is False
    assert payload["operation_mode"] in {"MANUAL", "AUTO"}

    catalog = client.get("/api/v1/assets/catalog")
    assert catalog.status_code == 200
    asset_payload = catalog.json()
    assert asset_payload["account_mode"] == "SIMULATION"
    assert asset_payload["items"] == []
    assert "FUTURES" in asset_payload["unavailable_product_types"]


def test_candles_and_signal_pipeline(client: TestClient) -> None:
    candles_res = client.get("/api/v1/candles", params={"instrument": "EUR/USD", "timeframe": "1m", "limit": 60})
    assert candles_res.status_code == 200
    assert len(candles_res.json()) == 60

    sig_res = client.get("/api/v1/signals/latest", params={"instrument": "EUR/USD", "timeframe": "1m"})
    assert sig_res.status_code == 200
    sig = sig_res.json()
    assert sig["direction"] in ("CALL", "PUT", "NO_TRADE")
    assert 0.0 <= sig["calibrated_probability"] <= 1.0
    assert 0 <= sig["confidence_score"] <= 100
    assert sig["technical_snapshot"]["sma_fast"] > 0


def test_historical_candle_persistence_and_idempotent_ingest(client: TestClient) -> None:
    hist_res = client.get("/api/v1/candles/history", params={"instrument": "EUR/USD", "timeframe": "1m", "limit": 60})
    assert hist_res.status_code == 200
    candles = hist_res.json()
    assert len(candles) == 60

    ingest_res = client.post(
        "/api/v1/candles/history/ingest",
        json={
            "instrument": "EUR/USD",
            "timeframe": "1m",
            "source": "pytest_replay",
            "candles": candles,
        },
    )
    assert ingest_res.status_code == 200
    assert ingest_res.json()["inserted_count"] == 0
    assert ingest_res.json()["total_stored"] >= 60


def test_multi_timeframe_market_intelligence(client: TestClient) -> None:
    res = client.get("/api/v1/market/intelligence", params={"instrument": "EUR/USD"})
    assert res.status_code == 200
    body = res.json()
    assert body["data_quality"]["valid"] is True
    assert len(body["mtf_report"]["timeframe_summaries"]) == 3
    tfs = [item["timeframe"] for item in body["mtf_report"]["timeframe_summaries"]]
    assert tfs == ["1m", "5m", "15m"]
    assert body["signal"]["direction"] in ("CALL", "PUT", "NO_TRADE")


def test_simulator_replay_lifecycle(client: TestClient) -> None:
    start_res = client.post(
        "/api/v1/replay/start",
        json={"instrument": "EUR/USD", "total_bars": 420, "initial_window": 375},
    )
    assert start_res.status_code == 200
    start_data = start_res.json()
    assert start_data["replay_state"]["active"] is True
    assert start_data["replay_state"]["cursor_index"] == 374

    step_res = client.post("/api/v1/replay/step", json={"steps": 5})
    assert step_res.status_code == 200
    assert step_res.json()["replay_state"]["cursor_index"] == 379

    reset_res = client.post("/api/v1/replay/reset")
    assert reset_res.status_code == 200
    assert reset_res.json()["replay_state"]["cursor_index"] == 374

    state_res = client.get("/api/v1/replay/state")
    assert state_res.status_code == 200
    assert state_res.json()["active"] is True


def test_ml_training_walk_forward_validation_and_controlled_promotion(client: TestClient) -> None:
    # 1. Train candidate model with lenient test gate -> VALIDATED, NOT auto-promoted
    train_res = client.post(
        "/api/v1/ml/train",
        json={
            "instrument": "EUR/USD",
            "timeframe": "1m",
            "algorithm": "logistic_regression",
            "total_bars": 320,
            "max_brier_score": 0.45,
            "max_ece": 0.45,
            "min_accuracy": 0.40,
        },
    )
    assert train_res.status_code == 200
    model = train_res.json()
    assert model["status"] == "VALIDATED"
    assert model["train_samples"] > 0
    assert model["test_samples"] > 0

    # Active model must still be None before owner promotion
    active_before = client.get("/api/v1/ml/active", params={"instrument": "EUR/USD", "timeframe": "1m"})
    assert active_before.status_code == 200
    assert active_before.json() is None

    # 2. Promoting without owner_confirmed=True is blocked (403)
    unconfirmed = client.post(
        f"/api/v1/ml/models/{model['model_id']}/promote",
        json={"owner_confirmed": False},
    )
    assert unconfirmed.status_code == 403

    # 3. Promoting with owner_confirmed=True activates model and powers inference
    promoted = client.post(
        f"/api/v1/ml/models/{model['model_id']}/promote",
        json={"owner_confirmed": True},
    )
    assert promoted.status_code == 200
    assert promoted.json()["status"] == "ACTIVE"

    active_after = client.get("/api/v1/ml/active", params={"instrument": "EUR/USD", "timeframe": "1m"})
    assert active_after.status_code == 200
    assert active_after.json()["model_id"] == model["model_id"]

    intel = client.get("/api/v1/market/intelligence", params={"instrument": "EUR/USD"})
    assert intel.status_code == 200
    sig = intel.json()["signal"]
    assert any(model["model_id"] in ev for ev in sig["supporting_evidence"])


def test_ml_validation_gate_rejects_failing_model_and_blocks_promotion(client: TestClient) -> None:
    rejected_res = client.post(
        "/api/v1/ml/train",
        json={
            "instrument": "GBP/USD",
            "timeframe": "1m",
            "algorithm": "hist_gradient_boosting",
            "total_bars": 300,
            "min_accuracy": 0.99,
        },
    )
    assert rejected_res.status_code == 200
    rejected = rejected_res.json()
    assert rejected["status"] == "REJECTED"

    promote_blocked = client.post(
        f"/api/v1/ml/models/{rejected['model_id']}/promote",
        json={"owner_confirmed": True},
    )
    assert promote_blocked.status_code == 400


def test_order_execution_and_idempotency(client: TestClient) -> None:
    payload = {
        "instrument": "EUR/USD",
        "timeframe": "1m",
        "direction": "CALL",
        "amount": 25.0,
        "expiry_seconds": 60,
        "mode": "SIMULATION",
        "idempotency_key": "idem-order-key-0001",
    }
    first = client.post("/api/v1/orders", json=payload)
    assert first.status_code == 200
    first_data = first.json()
    assert first_data["status"] in ("WON", "LOST")

    replay = client.post("/api/v1/orders", json=payload)
    assert replay.status_code == 200
    assert replay.json()["order_id"] == first_data["order_id"]


def test_idempotency_key_reuse_with_different_order_payload_is_rejected(client: TestClient) -> None:
    payload = {
        "instrument": "EUR/USD",
        "timeframe": "1m",
        "direction": "CALL",
        "amount": 20.0,
        "expiry_seconds": 60,
        "mode": "SIMULATION",
        "idempotency_key": "idem-payload-conflict-001",
    }
    first = client.post("/api/v1/orders", json=payload)
    assert first.status_code == 200

    conflicting = {**payload, "amount": 35.0}
    replay = client.post("/api/v1/orders", json=conflicting)
    assert replay.status_code == 400
    assert "Idempotency key conflict" in replay.json()["detail"]


def test_live_mode_is_locked_by_default(client: TestClient) -> None:
    mode_res = client.post("/api/v1/mode", json={"mode": "LIVE", "explicit_live_confirmation": True})
    assert mode_res.status_code == 403

    order_res = client.post(
        "/api/v1/orders",
        json={
            "instrument": "EUR/USD",
            "timeframe": "1m",
            "direction": "CALL",
            "amount": 20.0,
            "expiry_seconds": 60,
            "mode": "LIVE",
            "idempotency_key": "idem-live-blocked-001",
        },
    )
    assert order_res.status_code == 403


def test_emergency_stop_blocks_orders(client: TestClient) -> None:
    stop_res = client.post("/api/v1/risk/emergency-stop")
    assert stop_res.status_code == 200
    assert stop_res.json()["emergency_stopped"] is True

    order_res = client.post(
        "/api/v1/orders",
        json={
            "instrument": "EUR/USD",
            "timeframe": "1m",
            "direction": "PUT",
            "amount": 15.0,
            "expiry_seconds": 60,
            "mode": "SIMULATION",
            "idempotency_key": "idem-emergency-stop-001",
        },
    )
    assert order_res.status_code == 400


def test_bearer_auth_enforced_when_configured(secured_client: TestClient) -> None:
    unauth = secured_client.get("/api/v1/state")
    assert unauth.status_code == 401

    wrong = secured_client.get("/api/v1/state", headers={"Authorization": "Bearer wrong"})
    assert wrong.status_code == 401

    ok = secured_client.get("/api/v1/state", headers={"Authorization": "Bearer test-secret-token-12345"})
    assert ok.status_code == 200


def test_websocket_market_stream(client: TestClient) -> None:
    with client.websocket_connect("/ws/market/EUR/USD?timeframe=1m") as ws:
        msg = ws.receive_json()
        assert msg["type"] == "tick"
        assert msg["instrument"] == "EUR/USD"
        assert "close" in msg["candle"]


def test_order_lifecycle_10_states_audit_events(client: TestClient) -> None:
    res = client.post(
        "/api/v1/orders",
        json={
            "instrument": "EUR/USD",
            "timeframe": "1m",
            "direction": "CALL",
            "amount": 25.0,
            "expiry_seconds": 60,
            "mode": "SIMULATION",
            "idempotency_key": "idem-lifecycle-events-001",
        },
    )
    assert res.status_code == 200
    order = res.json()
    assert order["lifecycle_state"] == "SETTLED"
    assert order["correlation_id"].startswith("corr_")
    assert order["requires_reconciliation"] is False

    events_res = client.get(f"/api/v1/orders/{order['order_id']}/events")
    assert events_res.status_code == 200
    states = [e["to_state"] for e in events_res.json()]
    assert states == ["CREATED", "VALIDATED", "AUTHORIZED", "SUBMITTED", "ACCEPTED", "SETTLED"]


def test_unknown_timeout_never_resubmits_and_blocks_new_orders_until_reconciled(client: TestClient) -> None:
    policy = client.get("/api/v1/risk/policy").json()
    policy["cooldown_minutes"] = 0
    assert client.put("/api/v1/risk/policy", json=policy).status_code == 200
    connector = client.app.state.connector
    connector.queue_simulation_behavior("TIMEOUT", persistent_unknown=True)

    payload = {
        "instrument": "EUR/USD",
        "timeframe": "1m",
        "direction": "PUT",
        "amount": 20.0,
        "expiry_seconds": 60,
        "mode": "SIMULATION",
        "idempotency_key": "idem-timeout-unknown-001",
    }
    first = client.post("/api/v1/orders", json=payload)
    assert first.status_code == 200
    first_data = first.json()
    assert first_data["lifecycle_state"] == "UNKNOWN"
    assert first_data["status"] == "UNKNOWN"
    assert first_data["requires_reconciliation"] is True

    # Retrying with the exact same idempotency_key MUST NOT resubmit to broker
    dup = client.post("/api/v1/orders", json=payload)
    assert dup.status_code == 200
    assert dup.json()["order_id"] == first_data["order_id"]
    assert dup.json()["lifecycle_state"] == "UNKNOWN"
    assert "blocked" in (dup.json()["message"] or "").lower()

    # Opening a new trade while UNKNOWN order cannot reconcile MUST fail closed (400)
    blocked = client.post(
        "/api/v1/orders",
        json={
            "instrument": "EUR/USD",
            "timeframe": "1m",
            "direction": "CALL",
            "amount": 15.0,
            "expiry_seconds": 60,
            "mode": "SIMULATION",
            "idempotency_key": "idem-blocked-while-unknown-002",
        },
    )
    assert blocked.status_code == 400
    assert "UNKNOWN" in blocked.json()["detail"]

    # Recover broker connectivity and reconcile
    connector.set_persistent_unknown(False)
    rec = client.post("/api/v1/trading/reconcile")
    assert rec.status_code == 200
    rec_data = rec.json()
    assert rec_data["settled_count"] == 1
    assert rec_data["unknown_count"] == 0

    events_res = client.get(f"/api/v1/orders/{first_data['order_id']}/events")
    assert "UNKNOWN" in [e["to_state"] for e in events_res.json()]
    assert [e["to_state"] for e in events_res.json()][-1] == "SETTLED"

    # Subsequent trade now succeeds cleanly
    next_order = client.post(
        "/api/v1/orders",
        json={
            "instrument": "EUR/USD",
            "timeframe": "1m",
            "direction": "CALL",
            "amount": 15.0,
            "expiry_seconds": 60,
            "mode": "SIMULATION",
            "idempotency_key": "idem-after-reconcile-003",
        },
    )
    assert next_order.status_code == 200, next_order.text
    assert next_order.json()["lifecycle_state"] == "SETTLED"


def test_unexpected_post_dispatch_exception_is_unknown_and_never_resubmitted(client: TestClient, monkeypatch) -> None:
    connector = client.app.state.connector
    calls = {"count": 0}

    async def ambiguous_submit(**kwargs):
        calls["count"] += 1
        # Simulate an adapter exception after the broker request may have left the process.
        raise RuntimeError("adapter response parsing failed after dispatch")

    monkeypatch.setattr(connector, "submit_order", ambiguous_submit)
    payload = {
        "instrument": "EUR/USD",
        "timeframe": "1m",
        "direction": "CALL",
        "amount": 15.0,
        "expiry_seconds": 60,
        "mode": "SIMULATION",
        "idempotency_key": "idem-ambiguous-exception-001",
    }

    first = client.post("/api/v1/orders", json=payload)
    assert first.status_code == 200
    body = first.json()
    assert body["lifecycle_state"] == "UNKNOWN"
    assert body["status"] == "UNKNOWN"
    assert body["requires_reconciliation"] is True
    assert "reconciliation required" in body["message"].lower()

    replay = client.post("/api/v1/orders", json=payload)
    assert replay.status_code == 200
    assert replay.json()["order_id"] == body["order_id"]
    assert replay.json()["lifecycle_state"] == "UNKNOWN"
    assert calls["count"] == 1


def test_pending_order_auto_reconciles_before_new_trade_without_double_counting(client: TestClient) -> None:
    policy = client.get("/api/v1/risk/policy").json()
    policy["cooldown_minutes"] = 0
    assert client.put("/api/v1/risk/policy", json=policy).status_code == 200
    connector = client.app.state.connector
    connector.queue_simulation_behavior("PENDING")

    pending_res = client.post(
        "/api/v1/orders",
        json={
            "instrument": "EUR/USD",
            "timeframe": "1m",
            "direction": "CALL",
            "amount": 25.0,
            "expiry_seconds": 60,
            "mode": "SIMULATION",
            "idempotency_key": "idem-pending-first-001",
        },
    )
    assert pending_res.status_code == 200
    pending_order = pending_res.json()
    assert pending_order["lifecycle_state"] == "PENDING"
    assert pending_order["requires_reconciliation"] is True

    state_before = client.get("/api/v1/state").json()
    assert state_before["unresolved_orders_count"] == 1
    assert state_before["total_trades_today"] == 0

    # Submitting a new order auto-reconciles the PENDING order first, then opens the new order
    second_res = client.post(
        "/api/v1/orders",
        json={
            "instrument": "EUR/USD",
            "timeframe": "1m",
            "direction": "PUT",
            "amount": 25.0,
            "expiry_seconds": 60,
            "mode": "SIMULATION",
            "idempotency_key": "idem-second-after-pending-002",
        },
    )
    assert second_res.status_code == 200, second_res.text
    assert second_res.json()["lifecycle_state"] == "SETTLED"

    reconciled_first = client.get(f"/api/v1/orders/{pending_order['order_id']}").json()
    assert reconciled_first["lifecycle_state"] == "SETTLED"
    assert reconciled_first["settlement_outcome"] in ("WON", "LOST")

    state_after = client.get("/api/v1/state").json()
    assert state_after["unresolved_orders_count"] == 0
    assert state_after["total_trades_today"] == 2

    # Extra reconcile pass must be a no-op with zero double counting
    noop = client.post("/api/v1/trading/reconcile").json()
    assert noop["checked_count"] == 0
    assert client.get("/api/v1/state").json()["total_trades_today"] == 2


def test_phase6_strategies_endpoints_and_expanded_indicators(client: TestClient) -> None:
    sig_res = client.get("/api/v1/signals/latest", params={"instrument": "EUR/USD", "timeframe": "1m"})
    assert sig_res.status_code == 200
    snap = sig_res.json()["technical_snapshot"]
    assert "adx" in snap
    assert "stochastic_k" in snap
    assert "vwap" in snap
    assert "vwap_reliable" in snap

    list_res = client.get("/api/v1/strategies", params={"instrument": "EUR/USD", "timeframe": "1m"})
    assert list_res.status_code == 200
    body = list_res.json()
    assert len(body["strategies"]) == 8
    assert body["auto_selected"] is True
    assert sum(1 for s in body["strategies"] if s["selected"]) == 1

    pin_res = client.post(
        "/api/v1/strategies/select",
        json={"strategy_id": "rsi_reversal", "auto_select": False, "instrument": "EUR/USD", "timeframe": "1m"},
    )
    assert pin_res.status_code == 200
    assert pin_res.json()["selected_strategy_id"] == "rsi_reversal"
    assert pin_res.json()["auto_selected"] is False

    bad_res = client.post(
        "/api/v1/strategies/select",
        json={"strategy_id": "does_not_exist", "auto_select": False},
    )
    assert bad_res.status_code == 404


def test_phase6_signal_and_system_websockets(client: TestClient) -> None:
    with client.websocket_connect("/ws/signals?instrument=EUR/USD&timeframe=1m") as ws_sig:
        sig_msg = ws_sig.receive_json()
        assert sig_msg["type"] == "signal"
        assert sig_msg["instrument"] == "EUR/USD"
        assert "direction" in sig_msg["signal"]

    with client.websocket_connect("/ws/system") as ws_sys:
        sys_msg = ws_sys.receive_json()
        assert sys_msg["type"] == "system"
        assert sys_msg["execution_mode"] == "SIMULATION"
        assert "selected_strategy_id" in sys_msg
        assert "active_model_drift_status" in sys_msg


def test_phase7_random_forest_dataset_version_drift_check_and_manual_rollback(client: TestClient) -> None:
    rf_res = client.post(
        "/api/v1/ml/train",
        json={
            "instrument": "EUR/USD",
            "timeframe": "1m",
            "algorithm": "random_forest",
            "total_bars": 320,
            "max_brier_score": 0.45,
            "max_ece": 0.45,
            "min_accuracy": 0.40,
        },
    )
    assert rf_res.status_code == 200
    rf_model = rf_res.json()
    assert rf_model["algorithm"] == "random_forest"
    assert rf_model["status"] == "VALIDATED"
    assert rf_model["dataset_version"].startswith("ds_v2_")
    assert rf_model["feature_count"] == 17

    lr_res = client.post(
        "/api/v1/ml/train",
        json={
            "instrument": "EUR/USD",
            "timeframe": "1m",
            "algorithm": "logistic_regression",
            "total_bars": 320,
            "max_brier_score": 0.45,
            "max_ece": 0.45,
            "min_accuracy": 0.40,
        },
    )
    assert lr_res.status_code == 200
    lr_model = lr_res.json()

    # Promote LR model to ACTIVE
    prom = client.post(
        f"/api/v1/ml/models/{lr_model['model_id']}/promote",
        json={"owner_confirmed": True},
    )
    assert prom.status_code == 200
    assert prom.json()["status"] == "ACTIVE"

    # Run drift check on ACTIVE LR model (never auto-swaps)
    drift_res = client.post(f"/api/v1/ml/models/{lr_model['model_id']}/drift-check")
    assert drift_res.status_code == 200
    drift = drift_res.json()
    assert drift["model_id"] == lr_model["model_id"]
    assert drift["drift_status"] in ("HEALTHY", "WARNING", "DRIFT_DETECTED")
    assert client.get("/api/v1/ml/active", params={"instrument": "EUR/USD", "timeframe": "1m"}).json()["model_id"] == lr_model["model_id"]

    # Rollback without owner confirmation is blocked (403)
    unauth_rb = client.post(
        f"/api/v1/ml/models/{rf_model['model_id']}/rollback",
        json={"owner_confirmed": False, "reason": "Unauthorized attempt"},
    )
    assert unauth_rb.status_code == 403

    # Owner-confirmed rollback activates RF model and demotes LR back to VALIDATED
    rb = client.post(
        f"/api/v1/ml/models/{rf_model['model_id']}/rollback",
        json={"owner_confirmed": True, "reason": "Operator rollback after drift check"},
    )
    assert rb.status_code == 200
    rb_data = rb.json()
    assert rb_data["status"] == "ACTIVE"
    assert rb_data["rolled_back_from_model_id"] == lr_model["model_id"]

    active_now = client.get("/api/v1/ml/active", params={"instrument": "EUR/USD", "timeframe": "1m"}).json()
    assert active_now["model_id"] == rf_model["model_id"]


def test_phase8_performance_backtest_diagnostics_and_five_step_live_gate(client: TestClient) -> None:
    # 1. Submit a simulation order and inspect mode-isolated performance report
    order_res = client.post(
        "/api/v1/orders",
        json={
            "instrument": "EUR/USD",
            "timeframe": "1m",
            "direction": "CALL",
            "amount": 25.0,
            "expiry_seconds": 60,
            "mode": "SIMULATION",
            "idempotency_key": "idem-phase8-perf-001",
        },
    )
    assert order_res.status_code == 200

    perf_sim = client.get("/api/v1/trading/performance", params={"mode": "SIMULATION"})
    assert perf_sim.status_code == 200
    sim_body = perf_sim.json()
    assert sim_body["mode_filter"] == "SIMULATION"
    assert sim_body["simulation_summary"]["total_trades"] >= 1
    assert sim_body["live_summary"]["total_trades"] == 0
    assert len(sim_body["by_asset"]) >= 1
    assert len(sim_body["by_regime"]) >= 1

    # 2. Walk-forward backtest endpoint
    bt_res = client.post(
        "/api/v1/backtest/run",
        json={
            "instrument": "EUR/USD",
            "timeframe": "1m",
            "strategy_id": "regime_adaptive",
            "stake_amount": 25.0,
            "lookback_bars": 120,
            "expiry_bars": 1,
        },
    )
    assert bt_res.status_code == 200
    bt_body = bt_res.json()
    assert bt_body["bars_evaluated"] == 120
    assert bt_body["wins"] + bt_body["losses"] == bt_body["total_trades"]

    # 3. System diagnostics and 5-step live readiness gate
    diag_res = client.get("/api/v1/system/diagnostics", params={"instrument": "EUR/USD", "timeframe": "1m"})
    assert diag_res.status_code == 200
    diag = diag_res.json()
    assert diag["overall_status"] in ("PASS", "WARN", "FAIL")
    assert len(diag["checks"]) >= 5
    gates = diag["live_readiness"]["gates"]
    assert len(gates) == 5
    assert diag["live_readiness"]["overall_ready"] is False
    assert diag["live_readiness"]["current_mode"] == "SIMULATION"

    readiness_res = client.get("/api/v1/trading/live-readiness")
    assert readiness_res.status_code == 200
    assert len(readiness_res.json()["gates"]) == 5


def test_phase10_broker_dry_run_endpoint_and_auth_isolation(
    client: TestClient,
    secured_client: TestClient,
) -> None:
    dry_res = client.post("/api/v1/trading/broker-dry-run", json={"instrument": "EUR/USD"})
    assert dry_res.status_code == 200
    body = dry_res.json()
    assert body["connected"] is True
    assert body["dry_run_passed"] is True
    assert body["live_authorized"] is False
    assert body["simulation_locked"] is True
    assert body["market_price"] > 0
    assert len(client.get("/api/v1/orders").json()) == 0

    unauth_res = secured_client.post("/api/v1/trading/broker-dry-run", json={"instrument": "EUR/USD"})
    assert unauth_res.status_code == 401

    auth_res = secured_client.post(
        "/api/v1/trading/broker-dry-run",
        headers={"Authorization": "Bearer test-secret-token-12345"},
        json={"instrument": "EUR/USD"},
    )
    assert auth_res.status_code == 200
    assert auth_res.json()["simulation_locked"] is True


def test_latency_summary_and_connection_status_are_explicit(client: TestClient) -> None:
    status_res = client.get("/api/v1/connection/status")
    assert status_res.status_code == 200
    status_data = status_res.json()
    assert status_data["connection_state"] == "DISCONNECTED"
    assert status_data["session_verified"] is False

    summary_res = client.get("/api/v1/latency/summary", params={"window": "5m"})
    assert summary_res.status_code == 200
    body = summary_res.json()
    assert body["window"] == "5m"
    assert body["metrics"]["backend_processing"]["available"] is False
    assert body["metrics"]["broker_rtt"]["available"] is False
    assert body["broker_rtt_status"] == "NOT_MEASURED"


def test_latency_history_is_bounded_and_empty_when_not_measured(client: TestClient) -> None:
    res = client.get("/api/v1/latency/history", params={"metric": "broker_rtt", "limit": 20})
    assert res.status_code == 200
    assert res.json() == []


def test_latency_endpoints_require_bearer_token_when_configured(secured_client: TestClient) -> None:
    res = secured_client.get("/api/v1/latency/summary")
    assert res.status_code == 401
    authorized = secured_client.get(
        "/api/v1/latency/summary",
        headers={"Authorization": "Bearer test-secret-token-12345"},
    )
    assert authorized.status_code == 200



def test_hybrid_paper_performance_endpoint_isolated_and_read_only(client: TestClient) -> None:
    response = client.get("/api/v1/hybrid/paper/performance")
    assert response.status_code == 200, response.text
    payload = response.json()
    assert payload["source"] == "LOCAL_SQLITE_PAPER_LEDGER"
    assert payload["is_broker_data"] is False
    assert payload["summary"]["trades"] == 0
    assert payload["recent_trades"] == []
    assert "model_id" in payload["breakdowns"]

    # Snapshot metadata must be present and timezone-aware UTC.
    generated_at = datetime.fromisoformat(payload["generated_at"].replace("Z", "+00:00"))
    assert generated_at.tzinfo is not None
    assert generated_at.utcoffset() == timedelta(0)

    # The endpoint enforces the documented recent-row bounds.
    assert client.get(
        "/api/v1/hybrid/paper/performance", params={"recent_limit": 1}
    ).status_code == 200
    assert client.get(
        "/api/v1/hybrid/paper/performance", params={"recent_limit": 0}
    ).status_code == 422
    assert client.get(
        "/api/v1/hybrid/paper/performance", params={"recent_limit": 201}
    ).status_code == 422

    # The dedicated paper endpoint must not expose or mutate legacy execution orders.
    assert client.get("/api/v1/orders").json() == []


def test_hybrid_paper_performance_endpoint_requires_bearer_when_configured(
    secured_client: TestClient,
) -> None:
    unauthenticated = secured_client.get("/api/v1/hybrid/paper/performance")
    assert unauthenticated.status_code == 401
    authorized = secured_client.get(
        "/api/v1/hybrid/paper/performance",
        headers={"Authorization": "Bearer test-secret-token-12345"},
    )
    assert authorized.status_code == 200
    assert authorized.json()["is_broker_data"] is False

def test_reconciliation_keyerror_keeps_order_unknown_and_blocks_new_trades(client: TestClient, monkeypatch) -> None:
    connector = client.app.state.connector
    connector.queue_simulation_behavior("TIMEOUT", persistent_unknown=True)
    payload = {
        "instrument": "EUR/USD",
        "timeframe": "1m",
        "direction": "CALL",
        "amount": 10.0,
        "expiry_seconds": 60,
        "mode": "SIMULATION",
        "idempotency_key": "idem-keyerror-reconcile-001",
    }
    submitted = client.post("/api/v1/orders", json=payload)
    assert submitted.status_code == 200
    order = submitted.json()
    assert order["lifecycle_state"] == "UNKNOWN"

    async def missing_is_not_authoritative_absence(order_id: str, correlation_id=None):
        raise KeyError(f"temporary lookup miss: {order_id}")

    monkeypatch.setattr(connector, "reconcile_order", missing_is_not_authoritative_absence)
    reconciled = client.post("/api/v1/trading/reconcile")
    assert reconciled.status_code == 200
    summary = reconciled.json()
    assert summary["unknown_count"] == 1
    assert summary["failed_count"] == 0

    current = client.get(f"/api/v1/orders/{order['order_id']}").json()
    assert current["lifecycle_state"] == "UNKNOWN"
    assert current["status"] == "UNKNOWN"
    assert current["requires_reconciliation"] is True

    blocked = client.post(
        "/api/v1/orders",
        json={
            **payload,
            "direction": "PUT",
            "idempotency_key": "idem-keyerror-new-order-blocked-002",
        },
    )
    assert blocked.status_code == 400
    assert "UNKNOWN" in blocked.json()["detail"]
