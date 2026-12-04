"""Combines validated AI output with risk policy; never places orders."""
from __future__ import annotations

from dataclasses import dataclass
from datetime import datetime
from decimal import Decimal

from .ai_signal_gateway import AISignal, FeatureSet, SignalGateway, SignalDecision
from .risk_engine import PortfolioRiskState, RiskAssessment, RiskEngine


@dataclass(frozen=True, slots=True)
class CoordinatedDecision:
    accepted: bool
    reasons: tuple[str, ...]
    risk: RiskAssessment | None


class DecisionCoordinator:
    def __init__(self, signal_gateway: SignalGateway, risk_engine: RiskEngine) -> None:
        self.signal_gateway = signal_gateway
        self.risk_engine = risk_engine

    def evaluate(
        self, *, signal: AISignal, features: FeatureSet,
        portfolio: PortfolioRiskState, payout_percent: Decimal,
        requested_stake: Decimal | None = None, now: datetime | None = None,
    ) -> CoordinatedDecision:
        signal_result = self.signal_gateway.validate(signal, features, now=now)
        if signal_result.decision != SignalDecision.ACCEPTED:
            return CoordinatedDecision(False, signal_result.reasons, None)
        if signal.action.value == "HOLD":
            return CoordinatedDecision(False, ("MODEL_HOLD",), None)

        risk = self.risk_engine.assess(
            portfolio=portfolio, provider=signal.provider, asset_id=signal.asset_id,
            timeframe_seconds=signal.timeframe_seconds, direction=signal.action.value,
            confidence=signal.confidence, model_id=signal.model_id,
            payout_percent=payout_percent, requested_stake=requested_stake,
        )
        return CoordinatedDecision(
            risk.decision.value == "APPROVED", risk.reasons, risk
        )
