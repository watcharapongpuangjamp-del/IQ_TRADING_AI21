"""Weighted strategy/model vote aggregation. Output is a signal proposal only."""
from __future__ import annotations

from dataclasses import dataclass
from .ai_signal_gateway import SignalAction
from .strategy_engine import StrategyVote


@dataclass(frozen=True, slots=True)
class EnsembleResult:
    action: SignalAction
    confidence: float
    agreement: float
    contributors: tuple[str, ...]
    rationale: str


class EnsembleEngine:
    def __init__(self, *, minimum_agreement: float = 0.60) -> None:
        if not 0 < minimum_agreement <= 1:
            raise ValueError("minimum_agreement must be in (0, 1]")
        self.minimum_agreement = minimum_agreement

    def combine(self, votes: tuple[StrategyVote, ...]) -> EnsembleResult:
        directional = [v for v in votes if v.action in (SignalAction.CALL, SignalAction.PUT)]
        if not directional:
            return EnsembleResult(SignalAction.HOLD, 0.0, 0.0, (), "NO_DIRECTIONAL_VOTES")
        call_weight = sum(max(0.0, min(1.0, v.confidence)) for v in directional if v.action == SignalAction.CALL)
        put_weight = sum(max(0.0, min(1.0, v.confidence)) for v in directional if v.action == SignalAction.PUT)
        total = call_weight + put_weight
        if total <= 0 or call_weight == put_weight:
            return EnsembleResult(SignalAction.HOLD, 0.0, 0.0, (), "VOTE_TIE_OR_ZERO_WEIGHT")
        action = SignalAction.CALL if call_weight > put_weight else SignalAction.PUT
        winning = call_weight if action == SignalAction.CALL else put_weight
        agreement = winning / total
        if agreement < self.minimum_agreement:
            return EnsembleResult(SignalAction.HOLD, 0.0, agreement, (), "INSUFFICIENT_AGREEMENT")
        contributors = tuple(v.strategy_id for v in directional if v.action == action)
        confidence = (winning / len(directional)) * agreement
        return EnsembleResult(action, min(1.0, confidence), agreement, contributors, "WEIGHTED_VOTE")
