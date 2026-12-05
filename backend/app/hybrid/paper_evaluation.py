"""Conservative paper-only Champion/Challenger evaluation.

This module reports eligibility for a controlled next test. It never promotes models,
changes runtime routing, or treats paper outcomes as verified broker labels.
"""
from __future__ import annotations

from dataclasses import dataclass
from datetime import datetime, timezone
from decimal import Decimal
from math import isfinite

from .paper_trading import PaperPerformance, PaperTrade, PaperTradeSimulator


@dataclass(frozen=True, slots=True)
class PaperEvaluationReport:
    champion_id: str
    challenger_id: str
    champion_metrics: PaperPerformance | None
    challenger_metrics: PaperPerformance | None
    eligible_for_next_test: bool
    reasons: tuple[str, ...]
    cohort: str


class PaperEvaluationGate:
    """Compare two models only within the same explicitly selected paper cohort."""

    def __init__(
        self, *, minimum_samples: int = 30,
        minimum_expectancy_improvement: Decimal = Decimal("0"),
        maximum_drawdown_increase: Decimal = Decimal("0"),
    ) -> None:
        if minimum_samples < 1:
            raise ValueError("minimum_samples must be positive")
        if not minimum_expectancy_improvement.is_finite() or minimum_expectancy_improvement < 0:
            raise ValueError("minimum_expectancy_improvement must be finite and nonnegative")
        if not maximum_drawdown_increase.is_finite() or maximum_drawdown_increase < 0:
            raise ValueError("maximum_drawdown_increase must be finite and nonnegative")
        self.minimum_samples = minimum_samples
        self.minimum_expectancy_improvement = minimum_expectancy_improvement
        self.maximum_drawdown_increase = maximum_drawdown_increase

    @staticmethod
    def _metrics(trades: tuple[PaperTrade, ...]) -> PaperPerformance:
        return PaperTradeSimulator._summarize(trades)

    def evaluate(
        self, simulator: PaperTradeSimulator, *, champion_id: str, challenger_id: str,
        provider: str, asset_id: str, timeframe_seconds: int,
        since: datetime, until: datetime,
    ) -> PaperEvaluationReport:
        if not champion_id or not challenger_id or champion_id == challenger_id:
            raise ValueError("Champion and challenger must be distinct non-empty model IDs")
        if not provider or not asset_id or timeframe_seconds < 1:
            raise ValueError("A valid provider, asset and timeframe are required")
        if since.tzinfo is None or until.tzinfo is None or until <= since:
            raise ValueError("Evaluation window must be timezone-aware and increasing")
        start = since.astimezone(timezone.utc)
        end = until.astimezone(timezone.utc)
        cohort = f"{provider}/{asset_id}/{timeframe_seconds}s/{start.isoformat()}..{end.isoformat()}"
        reasons: list[str] = []

        selected = tuple(
            trade for trade in simulator.snapshot()
            if trade.provider == provider
            and trade.asset_id == asset_id
            and trade.timeframe_seconds == timeframe_seconds
            and start <= trade.opened_at < end
            and trade.status == "SETTLED"
            and trade.outcome in {"WIN", "LOSS", "DRAW"}
            and trade.model_id in {champion_id, challenger_id}
        )
        champion_trades = tuple(t for t in selected if t.model_id == champion_id)
        challenger_trades = tuple(t for t in selected if t.model_id == challenger_id)

        champion_metrics = self._metrics(champion_trades) if champion_trades else None
        challenger_metrics = self._metrics(challenger_trades) if challenger_trades else None

        if champion_metrics is None:
            reasons.append("CHAMPION_PAPER_SAMPLES_MISSING")
        if challenger_metrics is None:
            reasons.append("CHALLENGER_PAPER_SAMPLES_MISSING")
        if champion_metrics and challenger_metrics:
            if champion_metrics.settled < self.minimum_samples or challenger_metrics.settled < self.minimum_samples:
                reasons.append("INSUFFICIENT_PAPER_SAMPLES")
            if champion_metrics.settled != challenger_metrics.settled:
                reasons.append("PAPER_SAMPLE_COUNT_MISMATCH")
            if (not champion_metrics.expectancy_per_settled_trade.is_finite()
                    or not challenger_metrics.expectancy_per_settled_trade.is_finite()
                    or not champion_metrics.max_drawdown.is_finite()
                    or not challenger_metrics.max_drawdown.is_finite()):
                reasons.append("NON_FINITE_PAPER_METRICS")
            else:
                improvement = (challenger_metrics.expectancy_per_settled_trade
                               - champion_metrics.expectancy_per_settled_trade)
                if improvement < self.minimum_expectancy_improvement:
                    reasons.append("EXPECTANCY_IMPROVEMENT_TOO_SMALL")
                drawdown_delta = challenger_metrics.max_drawdown - champion_metrics.max_drawdown
                if drawdown_delta > self.maximum_drawdown_increase:
                    reasons.append("DRAWDOWN_REGRESSION")
        return PaperEvaluationReport(
            champion_id=champion_id, challenger_id=challenger_id,
            champion_metrics=champion_metrics, challenger_metrics=challenger_metrics,
            eligible_for_next_test=not reasons, reasons=tuple(reasons), cohort=cohort,
        )
