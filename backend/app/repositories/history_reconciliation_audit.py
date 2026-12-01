"""Append-only local persistence for reconciliation results."""
from __future__ import annotations

import hashlib
import json
from datetime import datetime, timezone
from typing import Iterable
from uuid import uuid4

from sqlalchemy import select
from sqlalchemy.orm import Session

from app.connectors.history_reconciliation import ReconciliationResult
from app.models import HistoryReconciliationAuditModel


def save_reconciliation_results(
    db: Session,
    *,
    batch_id: str,
    results: Iterable[ReconciliationResult],
    evidence_id: str | None = None,
) -> list[HistoryReconciliationAuditModel]:
    if not batch_id or not batch_id.strip():
        raise ValueError("batch_id is required")
    saved: list[HistoryReconciliationAuditModel] = []
    for result in results:
        # Fail closed even if a future caller constructs an unsafe result.
        if result.learning_eligible:
            raise ValueError("history reconciliation cannot authorize learning")
        payload = {
            "batch_id": batch_id,
            "local_order_id": result.local_order_id,
            "broker_order_id": result.broker_order_id,
            "status": result.status,
            "identity_matched": result.identity_matched,
            "instrument_matched": result.instrument_matched,
            "expiry_matched": result.expiry_matched,
            "learning_eligible": False,
            "reason": result.reason,
            "evidence_id": evidence_id,
        }
        canonical = json.dumps(payload, sort_keys=True, separators=(",", ":"), ensure_ascii=False)
        digest = hashlib.sha256(canonical.encode("utf-8")).hexdigest()
        existing = db.scalar(select(HistoryReconciliationAuditModel).where(
            HistoryReconciliationAuditModel.result_sha256 == digest
        ))
        if existing is not None:
            saved.append(existing)
            continue
        row = HistoryReconciliationAuditModel(
            audit_id=f"hra_{uuid4().hex}",
            batch_id=batch_id,
            result_sha256=digest,
            local_order_id=result.local_order_id,
            broker_order_id=result.broker_order_id,
            status=result.status,
            identity_matched=result.identity_matched,
            instrument_matched=result.instrument_matched,
            expiry_matched=result.expiry_matched,
            learning_eligible=False,
            reason=result.reason[:512],
            evidence_id=evidence_id,
            created_at=datetime.now(timezone.utc),
        )
        db.add(row)
        saved.append(row)
    db.commit()
    for row in saved:
        db.refresh(row)
    return saved


def list_reconciliation_results(
    db: Session, *, batch_id: str, limit: int = 100
) -> list[HistoryReconciliationAuditModel]:
    if not batch_id or not batch_id.strip():
        raise ValueError("batch_id is required")
    if isinstance(limit, bool) or not isinstance(limit, int) or not 1 <= limit <= 500:
        raise ValueError("limit must be between 1 and 500")
    return list(db.scalars(
        select(HistoryReconciliationAuditModel)
        .where(HistoryReconciliationAuditModel.batch_id == batch_id)
        .order_by(HistoryReconciliationAuditModel.created_at.asc())
        .limit(limit)
    ).all())
