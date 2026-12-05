"""Deterministic strategy registry and baseline evaluator.

Strategies produce observations, not orders. No broker or execution dependency exists here.
"""
from __future__ import annotations

from dataclasses import dataclass
from typing import Protocol

from .ai_signal_gateway import FeatureSet, SignalAction


@dataclass(frozen=True, slots=True)
class StrategyVote:
    strategy_id: str
    action: SignalAction
    confidence: float
    rationale: str


class Strategy(Protocol):
    strategy_id: str

    def evaluate(self, features: FeatureSet) -> StrategyVote: ...


class StrategyRegistry:
    def __init__(self) -> None:
        self._strategies: dict[str, Strategy] = {}

    def register(self, strategy: Strategy) -> None:
        key = strategy.strategy_id.strip()
        if not key:
            raise ValueError("strategy_id is required")
        if key in self._strategies:
            raise ValueError(f"Strategy already registered: {key}")
        self._strategies[key] = strategy

    def get(self, strategy_id: str) -> Strategy:
        try:
            return self._strategies[strategy_id]
        except KeyError as exc:
            raise KeyError(f"Unknown strategy: {strategy_id}") from exc

    def evaluate_all(self, features: FeatureSet) -> tuple[StrategyVote, ...]:
        return tuple(self._strategies[key].evaluate(features) for key in sorted(self._strategies))


class MomentumTrendStrategy:
    """Transparent baseline; deliberately not represented as trained ML."""

    strategy_id = "momentum_trend_v1"

    def __init__(self, *, minimum_spread: float = 0.0002, minimum_momentum: float = 0.0001) -> None:
        if minimum_spread < 0 or minimum_momentum < 0:
            raise ValueError("Strategy thresholds must be nonnegative")
        self.minimum_spread = minimum_spread
        self.minimum_momentum = minimum_momentum

    def evaluate(self, features: FeatureSet) -> StrategyVote:
        spread = features.values.get("sma_spread_pct")
        momentum = features.values.get("momentum_5")
        if spread is None or momentum is None:
            return StrategyVote(self.strategy_id, SignalAction.HOLD, 0.0, "REQUIRED_FEATURE_MISSING")
        if spread >= self.minimum_spread and momentum >= self.minimum_momentum:
            strength = min(1.0, 0.55 + abs(spread) * 100 + abs(momentum) * 50)
            return StrategyVote(self.strategy_id, SignalAction.CALL, strength, "TREND_AND_MOMENTUM_UP")
        if spread <= -self.minimum_spread and momentum <= -self.minimum_momentum:
            strength = min(1.0, 0.55 + abs(spread) * 100 + abs(momentum) * 50)
            return StrategyVote(self.strategy_id, SignalAction.PUT, strength, "TREND_AND_MOMENTUM_DOWN")
        return StrategyVote(self.strategy_id, SignalAction.HOLD, 0.0, "NO_CLEAR_ALIGNMENT")
