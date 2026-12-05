"""Bounded adaptive strategy weights derived only from completed training outcomes."""
from __future__ import annotations

from dataclasses import dataclass
from math import isfinite


@dataclass(frozen=True, slots=True)
class StrategyPerformance:
    strategy_id: str
    wins: int
    losses: int
    draws: int = 0


class AdaptiveWeighting:
    """Smoothed win-rate weights; requires a caller-supplied training window."""

    def __init__(self, *, prior_wins: float = 1.0, prior_losses: float = 1.0,
                 minimum_weight: float = 0.25, maximum_weight: float = 2.0) -> None:
        if prior_wins <= 0 or prior_losses <= 0:
            raise ValueError("Priors must be positive")
        if not 0 < minimum_weight <= maximum_weight:
            raise ValueError("Invalid weight bounds")
        self.prior_wins = prior_wins
        self.prior_losses = prior_losses
        self.minimum_weight = minimum_weight
        self.maximum_weight = maximum_weight

    def calculate(self, performance: tuple[StrategyPerformance, ...]) -> dict[str, float]:
        weights: dict[str, float] = {}
        for row in performance:
            if not row.strategy_id.strip() or min(row.wins, row.losses, row.draws) < 0:
                raise ValueError("Invalid strategy performance row")
            total = row.wins + row.losses
            rate = (row.wins + self.prior_wins) / (total + self.prior_wins + self.prior_losses)
            # Neutral 50% maps to weight 1.0; draws do not distort win/loss rate.
            weight = 2.0 * rate
            if not isfinite(weight):
                raise ValueError("Non-finite adaptive weight")
            weights[row.strategy_id] = min(self.maximum_weight, max(self.minimum_weight, weight))
        return weights
