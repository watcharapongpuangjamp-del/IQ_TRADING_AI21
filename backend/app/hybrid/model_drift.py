"""Deterministic feature-distribution drift checks; observation only, never auto-promotes models."""
from __future__ import annotations

import math
from dataclasses import dataclass
from typing import Mapping, Sequence


@dataclass(frozen=True, slots=True)
class FeatureDrift:
    feature: str
    psi: float
    standardized_mean_shift: float
    drifted: bool


@dataclass(frozen=True, slots=True)
class DriftReport:
    baseline_samples: int
    current_samples: int
    features: tuple[FeatureDrift, ...]
    drift_detected: bool
    reasons: tuple[str, ...]


class ModelDriftMonitor:
    """Compare baseline and recent feature windows using PSI and mean-shift gates.

    PSI bins are fixed from baseline min/max, so the current window cannot redefine
    the reference distribution. A small epsilon prevents zero-frequency divisions.
    """

    def __init__(self, *, minimum_samples: int = 30, bins: int = 10,
                 psi_threshold: float = 0.20,
                 mean_shift_threshold: float = 2.0,
                 epsilon: float = 1e-6) -> None:
        if minimum_samples < 2 or bins < 2 or psi_threshold <= 0:
            raise ValueError("Invalid drift monitor configuration")
        if mean_shift_threshold <= 0 or not 0 < epsilon < 0.01:
            raise ValueError("Invalid drift thresholds")
        self.minimum_samples = minimum_samples
        self.bins = bins
        self.psi_threshold = psi_threshold
        self.mean_shift_threshold = mean_shift_threshold
        self.epsilon = epsilon

    @staticmethod
    def _validate(rows: Sequence[Mapping[str, float]], names: tuple[str, ...]) -> None:
        if not rows:
            raise ValueError("Drift windows cannot be empty")
        for row in rows:
            if tuple(sorted(row)) != names:
                raise ValueError("Feature schema mismatch in drift window")
            if any(not math.isfinite(float(row[name])) for name in names):
                raise ValueError("Drift features must be finite")

    def _psi(self, baseline: list[float], current: list[float]) -> float:
        low, high = min(baseline), max(baseline)
        if high == low:
            # A constant baseline is a point mass. Any changed current values are
            # treated as out-of-reference observations, not silently normalized away.
            base_counts = [len(baseline)] + [0] * self.bins
            cur_counts = [sum(value == low for value in current)] + [
                sum(value != low for value in current)
            ] + [0] * (self.bins - 1)
            base_counts = base_counts[:self.bins + 1]
        else:
            width = (high - low) / self.bins
            base_counts = [0] * self.bins
            cur_counts = [0] * self.bins
            for value in baseline:
                index = min(self.bins - 1, int((value - low) / width))
                base_counts[index] += 1
            for value in current:
                index = 0 if value < low else self.bins - 1 if value >= high else int((value - low) / width)
                cur_counts[index] += 1
        base_total, cur_total = len(baseline), len(current)
        score = 0.0
        for b_count, c_count in zip(base_counts, cur_counts):
            expected = max(self.epsilon, b_count / base_total)
            observed = max(self.epsilon, c_count / cur_total)
            score += (observed - expected) * math.log(observed / expected)
        return score

    def evaluate(self, baseline: Sequence[Mapping[str, float]],
                 current: Sequence[Mapping[str, float]]) -> DriftReport:
        if len(baseline) < self.minimum_samples or len(current) < self.minimum_samples:
            raise ValueError("Insufficient samples for drift evaluation")
        names = tuple(sorted(baseline[0]))
        if not names:
            raise ValueError("Drift features cannot be empty")
        self._validate(baseline, names)
        self._validate(current, names)
        findings = []
        for name in names:
            before = [float(row[name]) for row in baseline]
            after = [float(row[name]) for row in current]
            mean = sum(before) / len(before)
            variance = sum((value - mean) ** 2 for value in before) / len(before)
            std = math.sqrt(variance)
            shift = abs(sum(after) / len(after) - mean) / (std if std > 1e-12 else 1e-12)
            psi = self._psi(before, after)
            drifted = psi >= self.psi_threshold or shift >= self.mean_shift_threshold
            findings.append(FeatureDrift(name, psi, shift, drifted))
        flagged = tuple(item.feature for item in findings if item.drifted)
        reasons = tuple(f"FEATURE_DRIFT:{name}" for name in flagged)
        return DriftReport(len(baseline), len(current), tuple(findings), bool(flagged), reasons)
