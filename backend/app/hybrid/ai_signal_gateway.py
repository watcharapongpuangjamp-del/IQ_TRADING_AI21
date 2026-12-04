"""AI feature construction and fail-closed signal validation.

This module does not submit orders. It accepts only quality-gated market data,
builds deterministic numeric features, and validates model output metadata.
"""
from __future__ import annotations

from dataclasses import dataclass
from datetime import datetime, timedelta, timezone
from decimal import Decimal
from enum import Enum
from math import sqrt
from typing import Mapping

from .market_data_pipeline import MarketDataBatch


class SignalAction(str, Enum):
    CALL = "CALL"
    PUT = "PUT"
    HOLD = "HOLD"


class SignalDecision(str, Enum):
    ACCEPTED = "ACCEPTED"
    REJECTED = "REJECTED"


@dataclass(frozen=True, slots=True)
class FeatureSet:
    provider: str
    asset_id: str
    timeframe_seconds: int
    generated_at: datetime
    candle_count: int
    data_quality_score: int
    values: Mapping[str, float]


@dataclass(frozen=True, slots=True)
class AISignal:
    provider: str
    asset_id: str
    timeframe_seconds: int
    action: SignalAction
    confidence: float
    generated_at: datetime
    expires_at: datetime
    model_id: str
    rationale: str = ""


@dataclass(frozen=True, slots=True)
class SignalValidation:
    decision: SignalDecision
    reasons: tuple[str, ...]
    signal: AISignal


class FeatureBuilder:
    """Build a small deterministic baseline feature set from validated candles."""

    def __init__(self, *, minimum_candles: int = 20) -> None:
        if minimum_candles < 3:
            raise ValueError("minimum_candles must be at least 3")
        self.minimum_candles = minimum_candles

    def build(self, batch: MarketDataBatch) -> FeatureSet:
        if not batch.strategy_eligible:
            raise PermissionError("Market data failed the quality gate.")
        candles = batch.candles
        if len(candles) < self.minimum_candles:
            raise ValueError("Insufficient candles for feature construction.")
        closes = [float(c.close) for c in candles]
        if any(not (v > 0 and v < float("inf")) for v in closes):
            raise ValueError("Close prices must be finite and positive.")

        returns = [(b / a) - 1.0 for a, b in zip(closes, closes[1:])]
        recent = returns[-min(5, len(returns)):]
        mean_return = sum(recent) / len(recent)
        variance = sum((x - mean_return) ** 2 for x in recent) / len(recent)
        volatility = sqrt(variance)
        fast_window = min(5, len(closes))
        slow_window = min(20, len(closes))
        fast_mean = sum(closes[-fast_window:]) / fast_window
        slow_mean = sum(closes[-slow_window:]) / slow_window
        momentum = (closes[-1] / closes[-min(6, len(closes))]) - 1.0

        last = candles[-1]
        return FeatureSet(
            provider=last.provider, asset_id=last.asset_id,
            timeframe_seconds=last.timeframe_seconds,
            generated_at=batch.generated_at, candle_count=len(candles),
            data_quality_score=batch.quality.score,
            values={
                "return_1": returns[-1],
                "mean_return_5": mean_return,
                "realized_volatility_5": volatility,
                "sma_fast": fast_mean,
                "sma_slow": slow_mean,
                "sma_spread_pct": (fast_mean / slow_mean) - 1.0,
                "momentum_5": momentum,
            },
        )


class SignalGateway:
    """Validates AI output; intentionally has no broker/order dependency."""

    def __init__(
        self, *, minimum_confidence: float = 0.55,
        maximum_signal_age_seconds: int = 30,
        maximum_signal_lifetime_seconds: int = 120,
        maximum_feature_age_seconds: int = 120,
        minimum_data_quality_score: int = 90,
    ) -> None:
        if not 0 <= minimum_confidence <= 1:
            raise ValueError("minimum_confidence must be in [0, 1]")
        if maximum_signal_age_seconds <= 0 or maximum_signal_lifetime_seconds <= 0 or maximum_feature_age_seconds <= 0:
            raise ValueError("Signal and feature age limits must be positive")
        if not 0 <= minimum_data_quality_score <= 100:
            raise ValueError("minimum_data_quality_score must be between 0 and 100")
        self.minimum_confidence = minimum_confidence
        self.maximum_signal_age_seconds = maximum_signal_age_seconds
        self.maximum_signal_lifetime_seconds = maximum_signal_lifetime_seconds
        self.maximum_feature_age_seconds = maximum_feature_age_seconds
        self.minimum_data_quality_score = minimum_data_quality_score

    def validate(self, signal: AISignal, features: FeatureSet, *, now: datetime | None = None) -> SignalValidation:
        observed = now or datetime.now(timezone.utc)
        reasons: list[str] = []
        if observed.tzinfo is None:
            raise ValueError("now must be timezone-aware")
        observed = observed.astimezone(timezone.utc)

        if not isinstance(signal.action, SignalAction):
            reasons.append("INVALID_ACTION")
        if signal.provider != features.provider:
            reasons.append("PROVIDER_MISMATCH")
        if signal.asset_id != features.asset_id:
            reasons.append("ASSET_MISMATCH")
        if signal.timeframe_seconds != features.timeframe_seconds:
            reasons.append("TIMEFRAME_MISMATCH")
        if signal.generated_at.tzinfo is None or signal.expires_at.tzinfo is None or features.generated_at.tzinfo is None:
            reasons.append("NAIVE_SIGNAL_TIMESTAMP")
        else:
            generated = signal.generated_at.astimezone(timezone.utc)
            expires = signal.expires_at.astimezone(timezone.utc)
            feature_time = features.generated_at.astimezone(timezone.utc)
            feature_age = (observed - feature_time).total_seconds()
            if feature_age < 0:
                reasons.append("FUTURE_FEATURES")
            elif feature_age > self.maximum_feature_age_seconds:
                reasons.append("STALE_FEATURES")
            if generated < feature_time:
                reasons.append("SIGNAL_PRECEDES_FEATURES")
            age = (observed - generated).total_seconds()
            lifetime = (expires - generated).total_seconds()
            if age < 0:
                reasons.append("FUTURE_SIGNAL")
            elif age > self.maximum_signal_age_seconds:
                reasons.append("STALE_SIGNAL")
            if lifetime <= 0 or lifetime > self.maximum_signal_lifetime_seconds:
                reasons.append("INVALID_SIGNAL_LIFETIME")
            if observed >= expires:
                reasons.append("EXPIRED_SIGNAL")

        if not 0 <= signal.confidence <= 1:
            reasons.append("INVALID_CONFIDENCE")
        elif signal.action != SignalAction.HOLD and signal.confidence < self.minimum_confidence:
            reasons.append("LOW_CONFIDENCE")
        if not signal.model_id.strip():
            reasons.append("MISSING_MODEL_ID")
        if features.data_quality_score < self.minimum_data_quality_score:
            reasons.append("LOW_DATA_QUALITY")
        decision = SignalDecision.REJECTED if reasons else SignalDecision.ACCEPTED
        return SignalValidation(decision, tuple(dict.fromkeys(reasons)), signal)
