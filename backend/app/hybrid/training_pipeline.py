"""Small dependency-free logistic training and local model registry.

This is a baseline supervised trainer, not DQN/RL. The caller must provide chronological,
already-labeled examples and a separate holdout set. It never reads broker credentials,
connects to a broker, or promotes a model automatically.
"""
from __future__ import annotations

import json
import math
import sqlite3
from dataclasses import dataclass
from datetime import datetime, timezone
from pathlib import Path
from typing import Mapping
from uuid import uuid4


@dataclass(frozen=True, slots=True)
class TrainingExample:
    values: Mapping[str, float]
    label: int

    def __post_init__(self) -> None:
        if self.label not in (0, 1):
            raise ValueError("Binary label must be 0 or 1")
        if not self.values:
            raise ValueError("Training example requires features")
        if any(not key or not math.isfinite(value) for key, value in self.values.items()):
            raise ValueError("Feature names and values must be valid and finite")


@dataclass(frozen=True, slots=True)
class BinaryLogisticArtifact:
    model_id: str
    feature_names: tuple[str, ...]
    means: tuple[float, ...]
    scales: tuple[float, ...]
    weights: tuple[float, ...]
    bias: float
    trained_at: str
    train_samples: int


@dataclass(frozen=True, slots=True)
class ModelMetrics:
    samples: int
    accuracy: float
    log_loss: float


@dataclass(frozen=True, slots=True)
class ChallengerReport:
    champion_id: str | None
    challenger_id: str
    champion_metrics: ModelMetrics | None
    challenger_metrics: ModelMetrics
    eligible_for_promotion: bool
    reasons: tuple[str, ...]


def _sigmoid(value: float) -> float:
    value = max(-35.0, min(35.0, value))
    return 1.0 / (1.0 + math.exp(-value))


class LogisticTrainingPipeline:
    def __init__(self, *, learning_rate: float = 0.05, epochs: int = 300,
                 l2: float = 0.001, minimum_samples: int = 30) -> None:
        if learning_rate <= 0 or epochs < 1 or l2 < 0 or minimum_samples < 4:
            raise ValueError("Invalid training configuration")
        self.learning_rate = learning_rate
        self.epochs = epochs
        self.l2 = l2
        self.minimum_samples = minimum_samples

    def train(self, examples: tuple[TrainingExample, ...], *, model_id: str | None = None) -> BinaryLogisticArtifact:
        if len(examples) < self.minimum_samples:
            raise ValueError("Insufficient labeled examples")
        names = tuple(sorted(examples[0].values))
        if any(tuple(sorted(row.values)) != names for row in examples):
            raise ValueError("Training feature schema mismatch")
        labels = {row.label for row in examples}
        if len(labels) < 2:
            raise ValueError("Training requires both positive and negative labels")
        matrix = [[row.values[name] for name in names] for row in examples]
        means = [sum(row[i] for row in matrix) / len(matrix) for i in range(len(names))]
        scales = []
        for i, mean in enumerate(means):
            variance = sum((row[i] - mean) ** 2 for row in matrix) / len(matrix)
            scales.append(math.sqrt(variance) or 1.0)
        normalized = [[(row[i] - means[i]) / scales[i] for i in range(len(names))] for row in matrix]
        weights = [0.0] * len(names)
        bias = 0.0
        for _ in range(self.epochs):
            grad_w = [0.0] * len(names)
            grad_b = 0.0
            for row, example in zip(normalized, examples):
                probability = _sigmoid(sum(w * x for w, x in zip(weights, row)) + bias)
                error = probability - example.label
                grad_b += error
                for i, value in enumerate(row):
                    grad_w[i] += error * value
            count = len(examples)
            bias -= self.learning_rate * grad_b / count
            for i in range(len(weights)):
                weights[i] -= self.learning_rate * (grad_w[i] / count + self.l2 * weights[i])
        return BinaryLogisticArtifact(
            model_id=model_id or f"logistic-{uuid4().hex[:12]}",
            feature_names=names, means=tuple(means), scales=tuple(scales),
            weights=tuple(weights), bias=bias,
            trained_at=datetime.now(timezone.utc).isoformat(),
            train_samples=len(examples),
        )

    @staticmethod
    def predict_probability(artifact: BinaryLogisticArtifact, values: Mapping[str, float]) -> float:
        if tuple(sorted(values)) != artifact.feature_names:
            raise ValueError("Inference feature schema mismatch")
        normalized = [(values[name] - mean) / scale for name, mean, scale in zip(
            artifact.feature_names, artifact.means, artifact.scales
        )]
        if any(not math.isfinite(value) for value in normalized):
            raise ValueError("Inference features must be finite")
        return _sigmoid(sum(w * x for w, x in zip(artifact.weights, normalized)) + artifact.bias)

    def evaluate(self, artifact: BinaryLogisticArtifact,
                 examples: tuple[TrainingExample, ...]) -> ModelMetrics:
        if not examples:
            raise ValueError("Evaluation set cannot be empty")
        losses = []
        correct = 0
        for example in examples:
            probability = min(1 - 1e-12, max(1e-12, self.predict_probability(artifact, example.values)))
            predicted = int(probability >= 0.5)
            correct += predicted == example.label
            losses.append(-(example.label * math.log(probability) + (1 - example.label) * math.log(1 - probability)))
        return ModelMetrics(len(examples), correct / len(examples), sum(losses) / len(losses))


class LocalModelRegistry:
    """SQLite model metadata and champion pointer; model artifacts stay local."""

    def __init__(self, database_path: str | Path) -> None:
        self.database_path = str(database_path)
        if self.database_path != ":memory:":
            Path(self.database_path).expanduser().parent.mkdir(parents=True, exist_ok=True)
        with self._connect() as db:
            db.execute("""CREATE TABLE IF NOT EXISTS models (
                model_id TEXT PRIMARY KEY, artifact_json TEXT NOT NULL,
                metrics_json TEXT NOT NULL, created_at TEXT NOT NULL
            )""")
            db.execute("""CREATE TABLE IF NOT EXISTS model_roles (
                role TEXT PRIMARY KEY, model_id TEXT NOT NULL,
                FOREIGN KEY(model_id) REFERENCES models(model_id)
            )""")

    def _connect(self):
        db = sqlite3.connect(self.database_path, timeout=10)
        db.execute("PRAGMA foreign_keys=ON")
        return db

    @staticmethod
    def _artifact_dict(artifact: BinaryLogisticArtifact) -> dict:
        return {
            "model_id": artifact.model_id, "feature_names": artifact.feature_names,
            "means": artifact.means, "scales": artifact.scales, "weights": artifact.weights,
            "bias": artifact.bias, "trained_at": artifact.trained_at,
            "train_samples": artifact.train_samples,
        }

    def save(self, artifact: BinaryLogisticArtifact, metrics: ModelMetrics) -> None:
        payload = json.dumps(self._artifact_dict(artifact), sort_keys=True, allow_nan=False)
        metrics_payload = json.dumps({
            "samples": metrics.samples, "accuracy": metrics.accuracy,
            "log_loss": metrics.log_loss,
        }, sort_keys=True, allow_nan=False)
        with self._connect() as db:
            db.execute("INSERT INTO models VALUES (?, ?, ?, ?)", (
                artifact.model_id, payload, metrics_payload, datetime.now(timezone.utc).isoformat()
            ))

    def load(self, model_id: str) -> BinaryLogisticArtifact:
        with self._connect() as db:
            row = db.execute("SELECT artifact_json FROM models WHERE model_id=?", (model_id,)).fetchone()
        if row is None:
            raise KeyError(model_id)
        data = json.loads(row[0])
        return BinaryLogisticArtifact(
            model_id=data["model_id"], feature_names=tuple(data["feature_names"]),
            means=tuple(data["means"]), scales=tuple(data["scales"]),
            weights=tuple(data["weights"]), bias=data["bias"],
            trained_at=data["trained_at"], train_samples=data["train_samples"],
        )

    def champion_id(self) -> str | None:
        with self._connect() as db:
            row = db.execute("SELECT model_id FROM model_roles WHERE role='champion'").fetchone()
        return row[0] if row else None

    def promote(self, model_id: str) -> None:
        with self._connect() as db:
            exists = db.execute("SELECT 1 FROM models WHERE model_id=?", (model_id,)).fetchone()
            if not exists:
                raise KeyError(model_id)
            db.execute("INSERT INTO model_roles(role, model_id) VALUES('champion', ?) "
                       "ON CONFLICT(role) DO UPDATE SET model_id=excluded.model_id", (model_id,))


class ChampionChallengerGate:
    def __init__(self, *, minimum_samples: int = 30, minimum_log_loss_improvement: float = 0.005) -> None:
        if minimum_samples < 1 or minimum_log_loss_improvement < 0:
            raise ValueError("Invalid promotion gate configuration")
        self.minimum_samples = minimum_samples
        self.minimum_log_loss_improvement = minimum_log_loss_improvement

    def compare(self, *, champion_id: str | None, challenger_id: str,
                champion_metrics: ModelMetrics | None,
                challenger_metrics: ModelMetrics) -> ChallengerReport:
        reasons = []
        for label, metrics in (("CHALLENGER", challenger_metrics), ("CHAMPION", champion_metrics)):
            if metrics is None:
                continue
            if metrics.samples < 1 or not math.isfinite(metrics.accuracy) or not 0 <= metrics.accuracy <= 1:
                reasons.append(f"INVALID_{label}_METRICS")
            if not math.isfinite(metrics.log_loss) or metrics.log_loss < 0:
                reasons.append(f"INVALID_{label}_LOG_LOSS")
        if challenger_metrics.samples < self.minimum_samples:
            reasons.append("INSUFFICIENT_HOLDOUT_SAMPLES")
        if champion_id is None:
            reasons.append("NO_CHAMPION_REQUIRES_MANUAL_INITIAL_APPROVAL")
        elif champion_metrics is None:
            reasons.append("CHAMPION_METRICS_MISSING")
        else:
            if challenger_metrics.samples != champion_metrics.samples:
                reasons.append("HOLDOUT_SAMPLE_COUNT_MISMATCH")
            if challenger_metrics.log_loss > champion_metrics.log_loss - self.minimum_log_loss_improvement:
                reasons.append("LOG_LOSS_IMPROVEMENT_TOO_SMALL")
            if challenger_metrics.accuracy < champion_metrics.accuracy:
                reasons.append("ACCURACY_REGRESSION")
        eligible = not reasons
        return ChallengerReport(champion_id, challenger_id, champion_metrics,
                                challenger_metrics, eligible, tuple(reasons))
