from dataclasses import replace
from datetime import datetime, timedelta, timezone
from decimal import Decimal

import pytest

from app.hybrid.ai_signal_gateway import AISignal, SignalAction
from app.hybrid.paper_trading import PaperTradeSimulator


def make_signal(action=SignalAction.CALL):
    now = datetime(2026, 12, 4, 12, 0, tzinfo=timezone.utc)
    return AISignal("demo", "EURUSD", 60, action, 0.8, now,
                    now + timedelta(minutes=2), "test-model")


def test_paper_trade_settlement_win_loss_draw():
    simulator = PaperTradeSimulator()
    signal = make_signal()
    expiry = signal.generated_at + timedelta(minutes=1)
    trade = simulator.submit(signal=signal, entry_price=Decimal("1.1000"),
                             stake=Decimal("10"), payout_percent=Decimal("80"),
                             expires_at=expiry)
    settled = simulator.settle(trade.trade_id, exit_price=Decimal("1.1010"),
                               observed_at=expiry)
    assert settled.outcome == "WIN"
    assert settled.pnl == Decimal("8")
    with pytest.raises(ValueError):
        simulator.settle(trade.trade_id, exit_price=Decimal("1.1020"),
                         observed_at=expiry)


def test_paper_trade_rejects_hold_and_early_settlement():
    simulator = PaperTradeSimulator()
    signal = make_signal(SignalAction.HOLD)
    with pytest.raises(ValueError):
        simulator.submit(signal=signal, entry_price=Decimal("1"),
                         stake=Decimal("1"), payout_percent=Decimal("80"),
                         expires_at=signal.generated_at + timedelta(seconds=30))

    signal = make_signal()
    expiry = signal.generated_at + timedelta(seconds=30)
    trade = simulator.submit(signal=signal, entry_price=Decimal("1"),
                             stake=Decimal("1"), payout_percent=Decimal("80"),
                             expires_at=expiry)
    with pytest.raises(ValueError):
        simulator.settle(trade.trade_id, exit_price=Decimal("1"),
                         observed_at=expiry - timedelta(seconds=1))


def test_paper_trade_survives_restart_and_open_trade_is_recovered(tmp_path):
    database = tmp_path / "paper.sqlite3"
    simulator = PaperTradeSimulator(database)
    signal = make_signal()
    expiry = signal.generated_at + timedelta(minutes=1)
    trade = simulator.submit(signal=signal, entry_price=Decimal("1.1000"),
                             stake=Decimal("10"), payout_percent=Decimal("80"),
                             expires_at=expiry)

    restarted = PaperTradeSimulator(database)
    assert restarted.get(trade.trade_id).status == "OPEN"
    assert len(restarted.open_trades()) == 1

    settled = restarted.settle(trade.trade_id, exit_price=Decimal("1.1010"),
                               observed_at=expiry)
    reopened_again = PaperTradeSimulator(database)
    restored = reopened_again.get(trade.trade_id)
    assert restored.status == "SETTLED"
    assert restored.outcome == "WIN"
    assert restored.pnl == Decimal("8")
    assert settled.pnl == restored.pnl


def test_paper_performance_metrics_use_settled_trades_only(tmp_path):
    simulator = PaperTradeSimulator(tmp_path / "metrics.sqlite3")
    signal = make_signal()
    expiry = signal.generated_at + timedelta(minutes=1)
    win = simulator.submit(signal=signal, entry_price=Decimal("1.1000"),
                           stake=Decimal("10"), payout_percent=Decimal("80"),
                           expires_at=expiry)
    loss_signal = make_signal(SignalAction.PUT)
    loss = simulator.submit(signal=loss_signal, entry_price=Decimal("1.1000"),
                            stake=Decimal("10"), payout_percent=Decimal("80"),
                            expires_at=expiry)
    simulator.settle(win.trade_id, exit_price=Decimal("1.1010"), observed_at=expiry)
    simulator.settle(loss.trade_id, exit_price=Decimal("1.1020"), observed_at=expiry)

    metrics = simulator.performance()
    assert metrics.trades == 2
    assert metrics.settled == 2
    assert metrics.open_trades == 0
    assert metrics.wins == 1
    assert metrics.losses == 1
    assert metrics.win_rate == 0.5
    assert metrics.net_pnl == Decimal("-2")
    assert metrics.expectancy_per_settled_trade == Decimal("-1")
