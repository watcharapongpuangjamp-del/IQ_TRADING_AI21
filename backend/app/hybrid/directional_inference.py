"""Calibrated CALL/PUT selection from action-conditioned supervised outcomes.

Calibration must be fitted on a chronological calibration/holdout slice that was not
used to fit the base classifier. This module only emits an AISignal; it never places orders.
"""
from __future__ import annotations

import math
from dataclasses import dataclass
from datetime import datetime, timedelta, timezone
from decimal import Decimal
from typing import Mapping

from .ai_signal_gateway import AISignal, FeatureSet, SignalAction
from .training_pipeline import BinaryLogisticArtifact, LogisticTrainingPipeline


def _logit(probability: float) -> float:
    p = min(1.0 - 1e-9, max(1e-9, probability))
    return math.log(p / (1.0 - p))


def _sigmoid(value: float) -> float:
    value = max(-35.0, min(35.0, value))
    return 1.0 / (1.0 + math.exp(-value))


@dataclass(frozen=True, slots=True)
class PlattCalibration:
    slope: float
    intercept: float
    samples: int

    def apply(self, raw_probability: float) -> float:
        if not math.isfinite(raw_probability) or not 0 <= raw_probability <= 1:
            raise ValueError("Raw probability must be finite and in [0, 1]")
        return _sigmoid(self.slope * _logit(raw_probability) + self.intercept)


class PlattCalibrator:
    """One-dimensional logistic calibration fitted only on held-out predictions."""

    def __init__(self, *, minimum_samples: int = 30, iterations: int = 100) -> None:
        if minimum_samples < 4 or iterations < 1:
            raise ValueError("Invalid calibration configuration")
        self.minimum_samples = minimum_samples
        self.iterations = iterations

    def fit(self, probabilities: tuple[float, ...], labels: tuple[int, ...]) -> PlattCalibration:
        if len(probabilities) != len(labels) or len(labels) < self.minimum_samples:
            raise ValueError("Insufficient or mismatched calibration samples")
        if set(labels) != {0, 1}:
            raise ValueError("Calibration requires both outcome classes")
        if any(not math.isfinite(p) or not 0 <= p <= 1 for p in probabilities):
            raise ValueError("Probabilities must be finite and in [0, 1]")
        xs = [_logit(p) for p in probabilities]
        slope, intercept = 1.0, 0.0
        for _ in range(self.iterations):
            g_s = g_i = h_ss = h_si = h_ii = 0.0
            for x, label in zip(xs, labels):
                predicted = _sigmoid(slope * x + intercept)
                error = predicted - label
                weight = max(1e-9, predicted * (1.0 - predicted))
                g_s += error * x
                g_i += error
                h_ss += weight * x * x
                h_si += weight * x
                h_ii += weight
            determinant = h_ss * h_ii - h_si * h_si
            if determinant <= 1e-12:
                break
            delta_s = (h_ii * g_s - h_si * g_i) / determinant
            delta_i = (h_ss * g_i - h_si * g_s) / determinant
            slope -= delta_s
            intercept -= delta_i
            if max(abs(delta_s), abs(delta_i)) < 1e-7:
                break
        if not math.isfinite(slope) or not math.isfinite(intercept):
            raise ValueError("Calibration produced non-finite parameters")
        return PlattCalibration(slope, intercept, len(labels))


@dataclass(frozen=True, slots=True)
class DirectionalEvaluation:
    call_probability: float
    put_probability: float
    call_expected_value: float
    put_expected_value: float
    signal: AISignal


class DirectionalInferenceService:
    """Scores both candidate actions and fails closed to HOLD without calibrated edge."""

    def __init__(
        self, *, artifact: BinaryLogisticArtifact, calibration: PlattCalibration,
        payout: Decimal = Decimal("0.80"), minimum_expected_value: Decimal = Decimal("0"),
        minimum_probability_gap: float = 0.02, signal_lifetime_seconds: int = 60,
    ) -> None:
        if not payout.is_finite() or payout <= 0:
            raise ValueError("Payout must be a finite positive return ratio")
        if not minimum_expected_value.is_finite():
            raise ValueError("Minimum expected value must be finite")
        if not 0 <= minimum_probability_gap <= 1 or signal_lifetime_seconds <= 0:
            raise ValueError("Invalid directional inference limits")
        self.artifact = artifact
        self.calibration = calibration
        self.payout = payout
        self.minimum_expected_value = minimum_expected_value
        self.minimum_probability_gap = minimum_probability_gap
        self.signal_lifetime_seconds = signal_lifetime_seconds

    def evaluate(self, features: FeatureSet, *, now: datetime | None = None) -> DirectionalEvaluation:
        observed = now or datetime.now(timezone.utc)
        if observed.tzinfo is None:
            raise ValueError("now must be timezone-aware")
        values = dict(features.values)
        call_values: Mapping[str, float] = {**values, "action_call": 1.0, "action_put": 0.0}
        put_values: Mapping[str, float] = {**values, "action_call": 0.0, "action_put": 1.0}
        raw_call = LogisticTrainingPipeline.predict_probability(self.artifact, call_values)
        raw_put = LogisticTrainingPipeline.predict_probability(self.artifact, put_values)
        call_p = self.calibration.apply(raw_call)
        put_p = self.calibration.apply(raw_put)
        payout = float(self.payout)
        call_ev = call_p * payout - (1.0 - call_p)
        put_ev = put_p * payout - (1.0 - put_p)
        gap = abs(call_p - put_p)
        action = SignalAction.HOLD
        confidence = max(call_p, put_p)
        if gap >= self.minimum_probability_gap:
            if call_ev >= float(self.minimum_expected_value) and call_ev > put_ev:
                action = SignalAction.CALL
                confidence = call_p
            elif put_ev >= float(self.minimum_expected_value) and put_ev > call_ev:
                action = SignalAction.PUT
                confidence = put_p
        generated = observed.astimezone(timezone.utc)
        signal = AISignal(
            provider=features.provider, asset_id=features.asset_id,
            timeframe_seconds=features.timeframe_seconds, action=action,
            confidence=confidence, generated_at=generated,
            expires_at=generated + timedelta(seconds=self.signal_lifetime_seconds),
            model_id=self.artifact.model_id,
            rationale=("Calibrated action-conditioned probabilities; "
                       f"CALL={call_p:.4f}, PUT={put_p:.4f}, gap={gap:.4f}, "
                       f"EV_CALL={call_ev:.4f}, EV_PUT={put_ev:.4f}"),
        )
        return DirectionalEvaluation(call_p, put_p, call_ev, put_ev, signal)
