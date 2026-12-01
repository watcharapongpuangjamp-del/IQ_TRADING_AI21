"""Local-only immutable Practice history payload capture."""
from __future__ import annotations

import hashlib
import json
from datetime import datetime, timezone
from typing import Any
from uuid import uuid4

from sqlalchemy import select
from sqlalchemy.orm import Session

from app.models import PracticeHistoryCaptureModel


MAX_CAPTURE_BYTES = 2 * 1024 * 1024


def _canonical(value: Any) -> str:
    return json.dumps(value, sort_keys=True, separators=(",", ":"), ensure_ascii=False, allow_nan=False)


def save_practice_history_capture(
    db: Session,
    *,
    response: dict[str, Any],
    limit: int,
    offset: int,
    instrument: str | None,
) -> tuple[PracticeHistoryCaptureModel, bool]:
    if response.get("account_type") != "PRACTICE":
        raise PermissionError("Only explicitly identified Practice history can be captured.")
    if response.get("read_only") is not True or response.get("history_supported") is not True:
        raise ValueError("Only supported read-only broker history responses can be captured.")
    raw_records = response.get("records")
    if not isinstance(raw_records, (dict, list)):
        raise ValueError("History records must be an object or array.")
    payload_json = _canonical(raw_records)
    payload_bytes = payload_json.encode("utf-8")
    if len(payload_bytes) > MAX_CAPTURE_BYTES:
        raise ValueError("Practice history capture exceeds the 2 MiB local storage limit.")
    profile = response.get("schema_profile")
    if not isinstance(profile, dict):
        raise ValueError("History schema profile is missing.")
    profile_json = _canonical(profile)
    digest = hashlib.sha256(payload_bytes).hexdigest()
    existing = db.scalar(select(PracticeHistoryCaptureModel).where(
        PracticeHistoryCaptureModel.payload_sha256 == digest,
        PracticeHistoryCaptureModel.requested_limit == int(limit),
        PracticeHistoryCaptureModel.requested_offset == int(offset),
        PracticeHistoryCaptureModel.instrument_filter == instrument,
    ))
    if existing is not None:
        return existing, False
    rows = raw_records if isinstance(raw_records, list) else [raw_records]
    row = PracticeHistoryCaptureModel(
        capture_id=f"phc_{uuid4().hex}",
        payload_sha256=digest,
        connector="CRIPSY_NATIVE",
        account_type="PRACTICE",
        requested_limit=int(limit),
        requested_offset=int(offset),
        instrument_filter=instrument,
        record_count=len(rows),
        raw_payload_json=payload_json,
        schema_profile_json=profile_json,
        schema_verified=False,
        expiry_confirmation_available=False,
        created_at=datetime.now(timezone.utc),
    )
    db.add(row)
    db.commit()
    db.refresh(row)
    return row, True


def list_practice_history_captures(db: Session, limit: int = 50) -> list[PracticeHistoryCaptureModel]:
    if isinstance(limit, bool) or not isinstance(limit, int) or not 1 <= limit <= 200:
        raise ValueError("limit must be between 1 and 200")
    return list(db.scalars(
        select(PracticeHistoryCaptureModel)
        .order_by(PracticeHistoryCaptureModel.created_at.desc())
        .limit(limit)
    ).all())


def get_practice_history_capture(db: Session, capture_id: str) -> PracticeHistoryCaptureModel | None:
    return db.get(PracticeHistoryCaptureModel, capture_id)
