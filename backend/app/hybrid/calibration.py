"""Holdout-fitted Platt calibration for binary outcome probabilities.

Fit this only on a chronological calibration split that was not used for model training.
"""
from __future__ import annotations

import math
from dataclasses import dataclass


@dataclass(frozen=True, slots=True)
class PlattCalibration:
    slope: float
    intercept: float
    samples: int

    def __post_init__(self) -> None:
        if self.samples < 2 or not math.isfinite(self.slope) or not math.isfinite(self.intercept):
            raise ValueError("Invalid calibration artifact")

    def apply(self, probability: float) -> float:
        if not math.isfinite(probability) or not 0 <= probability <= 1:
            raise ValueError("Probability must be finite and within [0, 1]")
        clipped = min(1 - 1e-12, max(1e-12, probability))
        logit = math.log(clipped / (1 - clipped))
        value = max(-35.0, min(35.0, self.slope * logit + self.intercept))
        return 1.0 / (1.0 + math.exp(-value))


class PlattCalibrator:
    """Fits sigmoid(a * logit(p) + b) using holdout predictions and labels."""

    def __init__(self, *, minimum_samples: int = 30, learning_rate: float = 0.02,
                 epochs: int = 1500, l2: float = 0.001) -> None:
        if minimum_samples < 4 or learning_rate <= 0 or epochs < 1 or l2 < 0:
            raise ValueError("Invalid calibration configuration")
        self.minimum_samples = minimum_samples
        self.learning_rate = learning_rate
        self.epochs = epochs
        self.l2 = l2

    def fit(self, probabilities: tuple[float, ...],
            labels: tuple[int, ...]) -> PlattCalibration:
        if len(probabilities) != len(labels) or len(probabilities) < self.minimum_samples:
            raise ValueError("Insufficient or mismatched calibration samples")
        if set(labels) != {0, 1}:
            raise ValueError("Calibration requires both outcome classes")
        logits = []
        for probability in probabilities:
            if not math.isfinite(probability) or not 0 <= probability <= 1:
                raise ValueError("Input probabilities must be finite and within [0, 1]")
            p = min(1 - 1e-12, max(1e-12, probability))
            logits.append(math.log(p / (1 - p)))
        slope, intercept = 1.0, 0.0
        count = len(labels)
        for _ in range(self.epochs):
            grad_slope = self.l2 * slope
            grad_intercept = 0.0
            for logit, label in zip(logits, labels):
                z = max(-35.0, min(35.0, slope * logit + intercept))
                predicted = 1.0 / (1.0 + math.exp(-z))
                error = predicted - label
                grad_slope += error * logit / count
                grad_intercept += error / count
            slope -= self.learning_rate * grad_slope
            intercept -= self.learning_rate * grad_intercept
        return PlattCalibration(slope, intercept, count)
