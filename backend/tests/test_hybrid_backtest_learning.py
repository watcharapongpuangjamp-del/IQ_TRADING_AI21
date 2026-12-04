from datetime import datetime, timedelta, timezone
from decimal import Decimal as D

from app.hybrid.ai_signal_gateway import SignalAction
from app.hybrid.adaptive_weighting import AdaptiveWeighting, StrategyPerformance
from app.hybrid.backtest_engine import BacktestConfig, BacktestEngine
from app.hybrid.models import Candle
from app.hybrid.walk_forward import walk_forward_folds


START = datetime(2026, 1, 1, tzinfo=timezone.utc)


class AlwaysCall:
    strategy_id = "always_call"

    def evaluate(self, features):
        from app.hybrid.strategy_engine import StrategyVote
        return StrategyVote(self.strategy_id, SignalAction.CALL, 0.8, "test")


def candles(closes):
    rows = []
    for i, close in enumerate(closes):
        p = D(str(close))
        rows.append(Candle(
            provider="test", asset_id="A", timeframe_seconds=60,
            timestamp=START + timedelta(minutes=i),
            open=p, high=p + D("1"), low=p - D("1"), close=p,
        ))
    return rows


def test_backtest_uses_future_expiry_candle_and_calculates_pnl():
    rows = candles([100 + i for i in range(25)])
    result = BacktestEngine(BacktestConfig(
        expiry_candles=1, stake=D("10"), payout_percent=D("80"), minimum_candles=20
    )).run(rows, AlwaysCall())
    assert result.metrics.trades == 4
    assert result.metrics.wins == 4
    assert result.metrics.net_pnl == D("32.0")
    assert result.trades[0].signal_index == 19
    assert result.trades[0].expiry_index == 20


def test_backtest_counts_losses_and_draws():
    rows = candles([100 + i for i in range(20)] + [118, 118, 117, 117, 116])
    result = BacktestEngine(BacktestConfig(minimum_candles=20)).run(rows, AlwaysCall())
    assert result.metrics.losses >= 1
    assert result.metrics.draws >= 1


def test_backtest_rejects_mixed_series_and_duplicate_timestamps():
    rows = candles([100 + i for i in range(25)])
    engine = BacktestEngine()
    try:
        engine.run(rows + [Candle(
            provider="other", asset_id="A", timeframe_seconds=60,
            timestamp=rows[-1].timestamp + timedelta(minutes=1),
            open=D("1"), high=D("2"), low=D("0.5"), close=D("1"),
        )], AlwaysCall())
    except ValueError:
        pass
    else:
        raise AssertionError("Mixed series must fail")

    try:
        engine.run(rows + [rows[-1]], AlwaysCall())
    except ValueError:
        pass
    else:
        raise AssertionError("Duplicate timestamp must fail")


def test_walk_forward_folds_are_chronological_and_disjoint():
    folds = walk_forward_folds(list(range(30)), train_size=10, test_size=5, step_size=5)
    assert folds[0].train_end == folds[0].test_start
    assert folds[0].test_end == folds[1].train_start + 15
    assert folds[-1].test_end <= 30


def test_adaptive_weights_are_smoothed_and_bounded():
    weights = AdaptiveWeighting().calculate((
        StrategyPerformance("good", 8, 2),
        StrategyPerformance("bad", 1, 9),
    ))
    assert weights["good"] > 1
    assert weights["bad"] < 1
    assert 0.25 <= weights["bad"] <= 2.0
