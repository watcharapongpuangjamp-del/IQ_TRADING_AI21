"""Append-only local persistence for broker history mapping review evidence."""
from __future__ import annotations

import hashlib
import json
from datetime import datetime, timezone
from typing import Any, Mapping
from uuid import uuid4

from sqlalchemy import select
from sqlalchemy.orm import Session

from app.models import HistoryMappingEvidenceModel


def _canonical_json(value: Mapping[str, Any]) -> str:
    return json.dumps(value, sort_keys=True, separators=(",", ":"), ensure_ascii=False)


def save_mapping_evidence(
    db: Session,
    *,
    schema_profile: Mapping[str, Any],
    mapping: Mapping[str, Any],
    evidence: list[Mapping[str, Any]],
    reviewer: str,
    approved: bool,
    source_version: str,
) -> HistoryMappingEvidenceModel:
    if not reviewer.strip():
        raise ValueError("reviewer is required")
    if not source_version.strip():
        raise ValueError("source_version is required")

    schema_json = _canonical_json(schema_profile)
    mapping_json = _canonical_json(mapping)
    evidence_json = _canonical_json({"items": evidence, "reviewer": reviewer.strip(),
                                     "approved": bool(approved), "source_version": source_version.strip()})
    digest_input = _canonical_json({
        "schema_profile": schema_profile,
        "mapping": mapping,
        "evidence": evidence,
        "reviewer": reviewer.strip(),
        "approved": bool(approved),
        "source_version": source_version.strip(),
    })
    digest = hashlib.sha256(digest_input.encode("utf-8")).hexdigest()
    existing = db.scalar(select(HistoryMappingEvidenceModel).where(
        HistoryMappingEvidenceModel.evidence_sha256 == digest
    ))
    if existing is not None:
        return existing

    row = HistoryMappingEvidenceModel(
        evidence_id=f"hme_{uuid4().hex}",
        evidence_sha256=digest,
        schema_profile_json=schema_json,
        mapping_json=mapping_json,
        evidence_json=evidence_json,
        reviewer=reviewer.strip(),
        approved=bool(approved),
        source_version=source_version.strip(),
        created_at=datetime.now(timezone.utc),
    )
    db.add(row)
    db.commit()
    db.refresh(row)
    return row


def list_mapping_evidence(db: Session, limit: int = 50) -> list[HistoryMappingEvidenceModel]:
    if isinstance(limit, bool) or not isinstance(limit, int) or not 1 <= limit <= 200:
        raise ValueError("limit must be between 1 and 200")
    return list(db.scalars(
        select(HistoryMappingEvidenceModel)
        .order_by(HistoryMappingEvidenceModel.created_at.desc())
        .limit(limit)
    ).all())
