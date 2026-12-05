import sqlite3
from datetime import datetime, timedelta, timezone
from decimal import Decimal

import pytest

from app.hybrid.ai_signal_gateway import AISignal, SignalAction
from app.hybrid.paper_trading import PaperTradeSimulator


def make_signal(action=SignalAction.CALL, *, asset="EURUSD", model="test-model"):
    now = datetime(2026, 12, 4, 12, 0, tzinfo=timezone.utc)
    return AISignal("demo", asset, 60, action, 0.8, now,
                    now + timedelta(minutes=2), model)


def submit(simulator, signal, *, strategy="momentum"):
    expiry = signal.generated_at + timedelta(minutes=1)
    return simulator.submit(signal=signal, entry_price=Decimal("1.1000"),
                            stake=Decimal("10"), payout_percent=Decimal("80"),
                            expires_at=expiry, strategy_id=strategy)


def test_paper_trade_settlement_win_loss_draw():
    simulator = PaperTradeSimulator()
    signal = make_signal()
    trade = submit(simulator, signal)
    settled = simulator.settle(trade.trade_id, exit_price=Decimal("1.1010"),
                               observed_at=trade.expires_at)
    assert settled.outcome == "WIN"
    assert settled.pnl == Decimal("8")
    with pytest.raises(ValueError):
        simulator.settle(trade.trade_id, exit_price=Decimal("1.1020"),
                         observed_at=trade.expires_at)


def test_paper_trade_rejects_hold_and_early_settlement():
    simulator = PaperTradeSimulator()
    signal = make_signal(SignalAction.HOLD)
    with pytest.raises(ValueError):
        submit(simulator, signal)

    signal = make_signal()
    trade = submit(simulator, signal)
    with pytest.raises(ValueError):
        simulator.settle(trade.trade_id, exit_price=Decimal("1"),
                         observed_at=trade.expires_at - timedelta(seconds=1))


def test_paper_trade_survives_restart_and_open_trade_is_recovered(tmp_path):
    database = tmp_path / "paper.sqlite3"
    simulator = PaperTradeSimulator(database)
    trade = submit(simulator, make_signal())

    restarted = PaperTradeSimulator(database)
    restored_open = restarted.get(trade.trade_id)
    assert restored_open.status == "OPEN"
    assert restored_open.model_id == "test-model"
    assert restored_open.strategy_id == "momentum"
    assert len(restarted.open_trades()) == 1

    restarted.settle(trade.trade_id, exit_price=Decimal("1.1010"),
                     observed_at=trade.expires_at)
    restored = PaperTradeSimulator(database).get(trade.trade_id)
    assert restored.status == "SETTLED"
    assert restored.outcome == "WIN"
    assert restored.pnl == Decimal("8")


def test_paper_performance_metrics_use_settled_trades_only(tmp_path):
    simulator = PaperTradeSimulator(tmp_path / "metrics.sqlite3")
    win = submit(simulator, make_signal())
    loss = submit(simulator, make_signal(SignalAction.PUT, asset="GBPUSD", model="challenger"))
    simulator.settle(win.trade_id, exit_price=Decimal("1.1010"), observed_at=win.expires_at)
    simulator.settle(loss.trade_id, exit_price=Decimal("1.1020"), observed_at=loss.expires_at)

    metrics = simulator.performance()
    assert metrics.trades == 2
    assert metrics.settled == 2
    assert metrics.open_trades == 0
    assert metrics.wins == 1
    assert metrics.losses == 1
    assert metrics.win_rate == 0.5
    assert metrics.net_pnl == Decimal("-2")
    assert metrics.expectancy_per_settled_trade == Decimal("-1")


def test_performance_can_group_by_asset_model_and_strategy(tmp_path):
    simulator = PaperTradeSimulator(tmp_path / "grouped.sqlite3")
    first = submit(simulator, make_signal(asset="EURUSD", model="champion"), strategy="trend")
    second = submit(simulator, make_signal(SignalAction.PUT, asset="GBPUSD", model="challenger"), strategy="mean-reversion")
    simulator.settle(first.trade_id, exit_price=Decimal("1.1010"), observed_at=first.expires_at)
    simulator.settle(second.trade_id, exit_price=Decimal("1.1020"), observed_at=second.expires_at)

    by_asset = simulator.performance_by("asset_id")
    by_model = simulator.performance_by("model_id")
    by_strategy = simulator.performance_by("strategy_id")
    assert set(by_asset) == {"EURUSD", "GBPUSD"}
    assert by_model["champion"].net_pnl == Decimal("8")
    assert by_model["challenger"].net_pnl == Decimal("-10")
    assert by_strategy["trend"].wins == 1
    assert by_strategy["mean-reversion"].losses == 1
    with pytest.raises(ValueError):
        simulator.performance_by("outcome")


def test_existing_sqlite_ledger_is_migrated_without_losing_rows(tmp_path):
    database = tmp_path / "legacy.sqlite3"
    with sqlite3.connect(database) as db:
        db.execute("""CREATE TABLE paper_trades (
            trade_id TEXT PRIMARY KEY, provider TEXT NOT NULL, asset_id TEXT NOT NULL,
            timeframe_seconds INTEGER NOT NULL, direction TEXT NOT NULL, stake TEXT NOT NULL,
            payout_percent TEXT NOT NULL, entry_price TEXT NOT NULL, opened_at TEXT NOT NULL,
            expires_at TEXT NOT NULL, status TEXT NOT NULL, exit_price TEXT, settled_at TEXT,
            outcome TEXT, pnl TEXT
        )""")
        now = datetime(2026, 12, 4, 12, 0, tzinfo=timezone.utc).isoformat()
        expiry = (datetime(2026, 12, 4, 12, 1, tzinfo=timezone.utc)).isoformat()
        db.execute("INSERT INTO paper_trades VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                   ("legacy-id", "demo", "EURUSD", 60, "CALL", "10", "80", "1.1",
                    now, expiry, "OPEN", None, None, None, None))

    simulator = PaperTradeSimulator(database)
    legacy = simulator.get("legacy-id")
    assert legacy.status == "OPEN"
    assert legacy.model_id is None
    assert legacy.strategy_id is None
    assert simulator.performance_by("model_id")["UNASSIGNED"].open_trades == 1
