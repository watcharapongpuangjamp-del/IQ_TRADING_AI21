"""Local SQLite journal for model decisions and later outcome labels.

No network, cloud storage, credentials or broker execution is used. The caller chooses
the database path; production Android integration should use its local SQL boundary.
"""
from __future__ import annotations

import json
import sqlite3
from datetime import datetime, timezone
from pathlib import Path
from typing import Any
from uuid import uuid4

from .ai_signal_gateway import AISignal, FeatureSet


class DecisionDataset:
    def __init__(self, database_path: str | Path) -> None:
        self.database_path = str(database_path)
        if self.database_path != ":memory:":
            Path(self.database_path).expanduser().parent.mkdir(parents=True, exist_ok=True)
        with self._connect() as db:
            db.execute("""
                CREATE TABLE IF NOT EXISTS decisions (
                    decision_id TEXT PRIMARY KEY,
                    created_at TEXT NOT NULL,
                    provider TEXT NOT NULL,
                    asset_id TEXT NOT NULL,
                    timeframe_seconds INTEGER NOT NULL,
                    model_id TEXT NOT NULL,
                    action TEXT NOT NULL,
                    confidence REAL NOT NULL,
                    feature_json TEXT NOT NULL,
                    strategy_json TEXT NOT NULL,
                    outcome TEXT,
                    pnl TEXT,
                    labeled_at TEXT
                )
            """)
            db.execute("CREATE INDEX IF NOT EXISTS idx_decisions_asset_time ON decisions(asset_id, created_at)")

    def _connect(self) -> sqlite3.Connection:
        db = sqlite3.connect(self.database_path, timeout=10)
        db.row_factory = sqlite3.Row
        return db

    def record(
        self, *, signal: AISignal, features: FeatureSet,
        strategy_votes: tuple[dict[str, Any], ...] = (),
    ) -> str:
        if (signal.provider, signal.asset_id, signal.timeframe_seconds) != (
            features.provider, features.asset_id, features.timeframe_seconds
        ):
            raise ValueError("Signal and feature context mismatch")
        decision_id = str(uuid4())
        created_at = datetime.now(timezone.utc).isoformat()
        feature_json = json.dumps({
            "generated_at": features.generated_at.isoformat(),
            "candle_count": features.candle_count,
            "data_quality_score": features.data_quality_score,
            "values": dict(features.values),
        }, sort_keys=True, allow_nan=False)
        strategy_json = json.dumps(strategy_votes, sort_keys=True, allow_nan=False)
        with self._connect() as db:
            db.execute("""
                INSERT INTO decisions (
                    decision_id, created_at, provider, asset_id, timeframe_seconds,
                    model_id, action, confidence, feature_json, strategy_json
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """, (
                decision_id, created_at, signal.provider, signal.asset_id,
                signal.timeframe_seconds, signal.model_id, signal.action.value,
                signal.confidence, feature_json, strategy_json,
            ))
        return decision_id

    def label_outcome(
        self, decision_id: str, *, outcome: str, pnl: str | None = None,
    ) -> None:
        normalized = outcome.strip().upper()
        if normalized not in {"WIN", "LOSS", "DRAW", "EXPIRED", "UNKNOWN"}:
            raise ValueError("Unsupported outcome label")
        if pnl is not None:
            # Decimal-compatible text, validated without binary float conversion.
            from decimal import Decimal, InvalidOperation
            try:
                amount = Decimal(pnl)
            except InvalidOperation as exc:
                raise ValueError("pnl must be a decimal string") from exc
            if not amount.is_finite():
                raise ValueError("pnl must be finite")
            pnl = str(amount)
        with self._connect() as db:
            cursor = db.execute("""
                UPDATE decisions SET outcome=?, pnl=?, labeled_at=?
                WHERE decision_id=? AND outcome IS NULL
            """, (normalized, pnl, datetime.now(timezone.utc).isoformat(), decision_id))
            if cursor.rowcount != 1:
                raise KeyError("Decision not found or already labeled")

    def count(self) -> int:
        with self._connect() as db:
            return int(db.execute("SELECT COUNT(*) FROM decisions").fetchone()[0])

    def unlabeled_count(self) -> int:
        with self._connect() as db:
            return int(db.execute("SELECT COUNT(*) FROM decisions WHERE outcome IS NULL").fetchone()[0])
