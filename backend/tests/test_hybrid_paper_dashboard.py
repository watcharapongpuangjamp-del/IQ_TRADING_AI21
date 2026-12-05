import json
from datetime import datetime, timedelta, timezone
from decimal import Decimal

import pytest

from app.hybrid.ai_signal_gateway import AISignal, SignalAction
from app.hybrid.paper_dashboard import PaperDashboardService
from app.hybrid.paper_trading import PaperTradeSimulator


def _trade(simulator, *, model, asset, offset, win):
    opened = datetime(2026, 12, 4, tzinfo=timezone.utc) + timedelta(minutes=offset)
    signal = AISignal("practice-paper", asset, 60, SignalAction.CALL, 0.9,
                      opened, opened + timedelta(minutes=2), model)
    expiry = opened + timedelta(minutes=1)
    trade = simulator.submit(
        signal=signal, entry_price=Decimal("1.1000"), stake=Decimal("10"),
        payout_percent=Decimal("80"), expires_at=expiry, strategy_id="trend",
    )
    simulator.settle(
        trade.trade_id,
        exit_price=Decimal("1.1010") if win else Decimal("1.0990"),
        observed_at=expiry,
    )
    return trade


def test_dashboard_returns_json_safe_summary_breakdowns_and_recent_rows(tmp_path):
    simulator = PaperTradeSimulator(tmp_path / "dashboard.sqlite3")
    _trade(simulator, model="champion", asset="EURUSD", offset=0, win=True)
    _trade(simulator, model="challenger", asset="GBPUSD", offset=1, win=False)

    report = PaperDashboardService().build(simulator, recent_limit=1)
    assert report["source"] == "LOCAL_SQLITE_PAPER_LEDGER"
    assert report["is_broker_data"] is False
    generated_at = datetime.fromisoformat(report["generated_at"].replace("Z", "+00:00"))
    assert generated_at.tzinfo is not None
    assert generated_at.utcoffset() == timedelta(0)
    # API payloads must remain strict JSON: no NaN or Infinity values.
    json.dumps(report, allow_nan=False)
    assert report["summary"]["trades"] == 2
    assert report["summary"]["settled"] == 2
    assert report["summary"]["net_pnl"] == "-2"
    assert set(report["breakdowns"]["model_id"]) == {"champion", "challenger"}
    assert report["breakdowns"]["model_id"]["champion"]["net_pnl"] == "8"
    assert report["recent_trades"][0]["model_id"] == "challenger"
    assert len(report["limitations"]) >= 3


def test_dashboard_rejects_unsafe_limits_and_dimensions(tmp_path):
    simulator = PaperTradeSimulator(tmp_path / "dashboard-validation.sqlite3")
    service = PaperDashboardService()
    with pytest.raises(ValueError):
        service.build(simulator, recent_limit=0)
    with pytest.raises(ValueError):
        service.build(simulator, dimensions=("asset_id", "asset_id"))
    with pytest.raises(ValueError):
        service.build(simulator, dimensions=("password",))
