"""Leakage-aware historical strategy simulation; never connects to a broker.

Assumptions are explicit: enter at signal candle close, settle after N complete candles,
fixed stake, binary payout percentage, no spread/slippage/latency/ties are draws.
"""
from __future__ import annotations

from dataclasses import dataclass
from decimal import Decimal
from typing import Iterable

from .ai_signal_gateway import FeatureBuilder, SignalAction
from .market_data_pipeline import CandleQuality, MarketDataBatch
from .models import Candle
from .strategy_engine import Strategy


@dataclass(frozen=True, slots=True)
class BacktestConfig:
    expiry_candles: int = 1
    stake: Decimal = Decimal("1")
    payout_percent: Decimal = Decimal("80")
    minimum_candles: int = 20

    def __post_init__(self) -> None:
        if self.expiry_candles < 1 or self.minimum_candles < 3:
            raise ValueError("Expiry and minimum history must be positive")
        if not self.stake.is_finite() or self.stake <= 0:
            raise ValueError("Stake must be finite and positive")
        if not self.payout_percent.is_finite() or self.payout_percent < 0:
            raise ValueError("Payout must be finite and nonnegative")


@dataclass(frozen=True, slots=True)
class BacktestTrade:
    signal_index: int
    expiry_index: int
    action: SignalAction
    entry_price: Decimal
    exit_price: Decimal
    outcome: str
    pnl: Decimal


@dataclass(frozen=True, slots=True)
class BacktestMetrics:
    trades: int
    wins: int
    losses: int
    draws: int
    win_rate: float
    net_pnl: Decimal
    profit_factor: float
    max_drawdown: Decimal
    expectancy_per_trade: Decimal


@dataclass(frozen=True, slots=True)
class BacktestResult:
    trades: tuple[BacktestTrade, ...]
    metrics: BacktestMetrics


class BacktestEngine:
    def __init__(self, config: BacktestConfig | None = None) -> None:
        self.config = config or BacktestConfig()
        self.feature_builder = FeatureBuilder(minimum_candles=self.config.minimum_candles)

    def run(self, candles: Iterable[Candle], strategy: Strategy) -> BacktestResult:
        rows = tuple(candles)
        if not rows:
            return self._result(())
        series = {(c.provider, c.asset_id, c.timeframe_seconds) for c in rows}
        if len(series) != 1:
            raise ValueError("Backtest input must contain one provider/asset/timeframe series")
        rows = tuple(sorted(rows, key=lambda c: c.timestamp))
        if any(not c.close.is_finite() or c.close <= 0 for c in rows):
            raise ValueError("Backtest close prices must be finite and positive")
        if any(a.timestamp == b.timestamp for a, b in zip(rows, rows[1:])):
            raise ValueError("Backtest input contains duplicate timestamps")

        last_signal_index = len(rows) - self.config.expiry_candles - 1
        trades: list[BacktestTrade] = []
        for index in range(self.config.minimum_candles - 1, last_signal_index + 1):
            history = rows[:index + 1]
            last = history[-1]
            batch = MarketDataBatch(
                candles=history,
                quality=CandleQuality(100, True, (), 0, 0),
                generated_at=last.timestamp,
            )
            features = self.feature_builder.build(batch)
            vote = strategy.evaluate(features)
            if vote.action not in (SignalAction.CALL, SignalAction.PUT):
                continue
            if not 0 <= vote.confidence <= 1:
                continue

            expiry_index = index + self.config.expiry_candles
            entry = rows[index].close
            exit_price = rows[expiry_index].close
            if exit_price == entry:
                outcome, pnl = "DRAW", Decimal("0")
            elif (vote.action == SignalAction.CALL and exit_price > entry) or (
                vote.action == SignalAction.PUT and exit_price < entry
            ):
                outcome = "WIN"
                pnl = self.config.stake * self.config.payout_percent / Decimal("100")
            else:
                outcome = "LOSS"
                pnl = -self.config.stake
            trades.append(BacktestTrade(
                index, expiry_index, vote.action, entry, exit_price, outcome, pnl
            ))
        return self._result(tuple(trades))

    @staticmethod
    def _result(trades: tuple[BacktestTrade, ...]) -> BacktestResult:
        wins = sum(t.outcome == "WIN" for t in trades)
        losses = sum(t.outcome == "LOSS" for t in trades)
        draws = sum(t.outcome == "DRAW" for t in trades)
        gross_profit = sum((t.pnl for t in trades if t.pnl > 0), Decimal("0"))
        gross_loss = -sum((t.pnl for t in trades if t.pnl < 0), Decimal("0"))
        equity = peak = Decimal("0")
        max_drawdown = Decimal("0")
        for trade in trades:
            equity += trade.pnl
            peak = max(peak, equity)
            max_drawdown = max(max_drawdown, peak - equity)
        net = sum((t.pnl for t in trades), Decimal("0"))
        count = len(trades)
        metrics = BacktestMetrics(
            trades=count, wins=wins, losses=losses, draws=draws,
            win_rate=(wins / (wins + losses)) if wins + losses else 0.0,
            net_pnl=net,
            profit_factor=(float(gross_profit / gross_loss) if gross_loss else (float("inf") if gross_profit else 0.0)),
            max_drawdown=max_drawdown,
            expectancy_per_trade=(net / count if count else Decimal("0")),
        )
        return BacktestResult(trades, metrics)
