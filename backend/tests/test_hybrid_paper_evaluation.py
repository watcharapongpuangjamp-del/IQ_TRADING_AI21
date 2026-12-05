from datetime import datetime, timedelta, timezone
from decimal import Decimal

from app.hybrid.ai_signal_gateway import AISignal, SignalAction
from app.hybrid.paper_evaluation import PaperEvaluationGate
from app.hybrid.paper_trading import PaperTradeSimulator


def add_trade(simulator, *, model, index, win):
    opened = datetime(2026, 12, 1, tzinfo=timezone.utc) + timedelta(minutes=index)
    signal = AISignal("demo", "EURUSD", 60, SignalAction.CALL, 0.8,
                      opened, opened + timedelta(minutes=2), model)
    expiry = opened + timedelta(minutes=1)
    trade = simulator.submit(
        signal=signal, entry_price=Decimal("1.1000"), stake=Decimal("10"),
        payout_percent=Decimal("80"), expires_at=expiry, strategy_id="baseline",
    )
    exit_price = Decimal("1.1010") if win else Decimal("1.0990")
    simulator.settle(trade.trade_id, exit_price=exit_price, observed_at=expiry)
    return trade


def test_paper_gate_marks_better_challenger_eligible_for_next_test_only(tmp_path):
    simulator = PaperTradeSimulator(tmp_path / "paper-eval.sqlite3")
    for i in range(30):
        add_trade(simulator, model="champion", index=i, win=(i < 15))
        add_trade(simulator, model="challenger", index=i, win=(i < 20))

    gate = PaperEvaluationGate(
        minimum_samples=30,
        minimum_expectancy_improvement=Decimal("0.1"),
        maximum_drawdown_increase=Decimal("0"),
    )
    report = gate.evaluate(
        simulator, champion_id="champion", challenger_id="challenger",
        provider="demo", asset_id="EURUSD", timeframe_seconds=60,
        since=datetime(2026, 12, 1, tzinfo=timezone.utc),
        until=datetime(2026, 12, 2, tzinfo=timezone.utc),
    )
    assert report.eligible_for_next_test
    assert report.champion_metrics.settled == 30
    assert report.challenger_metrics.settled == 30
    assert report.challenger_metrics.expectancy_per_settled_trade > report.champion_metrics.expectancy_per_settled_trade
    assert "ELIGIBLE" not in report.reasons


def test_paper_gate_fails_closed_on_missing_or_mismatched_samples(tmp_path):
    simulator = PaperTradeSimulator(tmp_path / "paper-eval-gaps.sqlite3")
    for i in range(10):
        add_trade(simulator, model="champion", index=i, win=True)
    for i in range(9):
        add_trade(simulator, model="challenger", index=i, win=True)

    report = PaperEvaluationGate(minimum_samples=10).evaluate(
        simulator, champion_id="champion", challenger_id="challenger",
        provider="demo", asset_id="EURUSD", timeframe_seconds=60,
        since=datetime(2026, 12, 1, tzinfo=timezone.utc),
        until=datetime(2026, 12, 2, tzinfo=timezone.utc),
    )
    assert not report.eligible_for_next_test
    assert "INSUFFICIENT_PAPER_SAMPLES" in report.reasons
    assert "PAPER_SAMPLE_COUNT_MISMATCH" in report.reasons


def test_paper_gate_scopes_by_market_and_time_window(tmp_path):
    simulator = PaperTradeSimulator(tmp_path / "paper-eval-scope.sqlite3")
    add_trade(simulator, model="champion", index=0, win=True)
    add_trade(simulator, model="challenger", index=0, win=True)
    report = PaperEvaluationGate(minimum_samples=1).evaluate(
        simulator, champion_id="champion", challenger_id="challenger",
        provider="demo", asset_id="GBPUSD", timeframe_seconds=60,
        since=datetime(2026, 12, 1, tzinfo=timezone.utc),
        until=datetime(2026, 12, 2, tzinfo=timezone.utc),
    )
    assert not report.eligible_for_next_test
    assert "CHAMPION_PAPER_SAMPLES_MISSING" in report.reasons
    assert "CHALLENGER_PAPER_SAMPLES_MISSING" in report.reasons
