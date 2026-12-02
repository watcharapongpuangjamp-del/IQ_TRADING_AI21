"""Read-only, fail-closed reconciliation of captured Practice history."""
from __future__ import annotations

import hashlib
import json
from dataclasses import asdict
from typing import Any, Iterable
from uuid import uuid4

from app.connectors.history_mapping import HistoryFieldMapping, normalize_history_record
from app.connectors.history_mapping_review import FieldEvidence, review_history_mapping
from app.connectors.history_reconciliation import LocalOrderReference, reconcile_history
from app.connectors.history_validation import validate_history_record


def build_capture_reconciliation(
    *,
    capture: Any,
    evidence_snapshot: Any | None,
    local_orders: Iterable[Any],
) -> dict[str, Any]:
    """Reconcile one stored Practice capture; never mutates orders or learning data."""
    batch_id = f"hrb_{uuid4().hex}"
    base = {
        "batch_id": batch_id,
        "capture_id": capture.capture_id,
        "evidence_id": getattr(evidence_snapshot, "evidence_id", None),
        "account_type": capture.account_type,
        "read_only": True,
        "learning_eligible": False,
        "orders_mutated": False,
    }
    if capture.account_type != "PRACTICE":
        return {**base, "status": "REJECTED_NON_PRACTICE_CAPTURE", "issues": ["PRACTICE_CAPTURE_REQUIRED"], "results": []}
    try:
        capture_payload = json.loads(capture.raw_payload_json)
        capture_digest = hashlib.sha256(json.dumps(capture_payload, sort_keys=True, separators=(",", ":"), ensure_ascii=False, allow_nan=False).encode("utf-8")).hexdigest()
        if capture_digest != capture.payload_sha256:
            return {**base, "status": "BLOCKED_CAPTURE_INTEGRITY", "issues": ["CAPTURE_PAYLOAD_DIGEST_MISMATCH"], "results": []}
    except (TypeError, ValueError, json.JSONDecodeError):
        return {**base, "status": "BLOCKED_CAPTURE_INVALID", "issues": ["CAPTURE_PAYLOAD_INVALID"], "results": []}
    if evidence_snapshot is None:
        return {**base, "status": "BLOCKED_MAPPING_EVIDENCE_REQUIRED", "issues": ["MAPPING_EVIDENCE_REQUIRED"], "results": []}
    if not evidence_snapshot.approved:
        return {**base, "status": "BLOCKED_MAPPING_NOT_APPROVED", "issues": ["MAPPING_SNAPSHOT_NOT_APPROVED"], "results": []}

    try:
        profile = json.loads(capture.schema_profile_json)
        evidence_profile = json.loads(evidence_snapshot.schema_profile_json)
        mapping_data = json.loads(evidence_snapshot.mapping_json)
        evidence_data = json.loads(evidence_snapshot.evidence_json)
        digest_input = json.dumps({
            "schema_profile": evidence_profile,
            "mapping": mapping_data,
            "evidence": evidence_data.get("items", []),
            "reviewer": evidence_data.get("reviewer", ""),
            "approved": bool(evidence_data.get("approved", False)),
            "source_version": evidence_data.get("source_version", ""),
        }, sort_keys=True, separators=(",", ":"), ensure_ascii=False)
        actual_digest = hashlib.sha256(digest_input.encode("utf-8")).hexdigest()
        if bool(evidence_data.get("approved", False)) != bool(evidence_snapshot.approved):
            return {**base, "status": "BLOCKED_EVIDENCE_INTEGRITY", "issues": ["EVIDENCE_APPROVAL_STATE_MISMATCH"], "results": []}
        if actual_digest != evidence_snapshot.evidence_sha256:
            return {**base, "status": "BLOCKED_EVIDENCE_INTEGRITY", "issues": ["EVIDENCE_DIGEST_MISMATCH"], "results": []}
        if evidence_profile != profile:
            return {**base, "status": "BLOCKED_SCHEMA_PROFILE_MISMATCH", "issues": ["EVIDENCE_SCHEMA_PROFILE_MISMATCH"], "results": []}
        mapping = HistoryFieldMapping(**mapping_data)
        evidence_items = evidence_data.get("items", [])
        evidence = [FieldEvidence(**item) for item in evidence_items]
    except (TypeError, ValueError, KeyError, json.JSONDecodeError):
        return {**base, "status": "BLOCKED_INVALID_EVIDENCE_SNAPSHOT", "issues": ["EVIDENCE_SNAPSHOT_INVALID"], "results": []}

    review = review_history_mapping(mapping, evidence, profile)
    if not review.accepted:
        return {**base, "status": "BLOCKED_MAPPING_REVIEW", "issues": list(review.issues), "results": []}

    try:
        raw = json.loads(capture.raw_payload_json)
        records = raw if isinstance(raw, list) else [raw]
        normalized = [normalize_history_record(item, mapping) for item in records]
    except (TypeError, ValueError, json.JSONDecodeError):
        return {**base, "status": "BLOCKED_CAPTURE_INVALID", "issues": ["CAPTURE_PAYLOAD_INVALID"], "results": []}

    # Reconciliation emits exactly one leading result per broker record, in
    # source order, followed by LOCAL_ORDER_NOT_IN_HISTORY rows. Attach each
    # validation result by record position rather than broker ID: duplicate
    # broker IDs are intentionally retained as separate, flagged audit rows,
    # and a dict keyed by ID would silently overwrite one record's validation.
    validation_results = [validate_history_record(item) for item in normalized]
    local_refs = [
        LocalOrderReference(
            order_id=order.order_id,
            broker_order_id=order.broker_order_id,
            instrument=order.instrument,
            requested_expiry_seconds=order.expiry_seconds,
            submitted_expiry_seconds=order.expiry_seconds,
        )
        for order in local_orders
        if (order.mode or "").upper() == "PRACTICE" and order.broker_order_id
    ]
    results = reconcile_history(local_refs, normalized)
    rows = []
    for result_index, result in enumerate(results):
        validation_result = (
            validation_results[result_index]
            if result_index < len(validation_results)
            else None
        )
        rows.append({
            **asdict(result),
            "validation_valid": validation_result.valid if validation_result else None,
            "validation_issues": list(validation_result.issues) if validation_result else [],
            "learning_eligible": False,
        })
    return {
        **base,
        "status": "COMPLETED_READ_ONLY",
        "issues": [],
        "mapping_reviewed_fields": list(review.reviewed_fields),
        "record_count": len(normalized),
        "local_practice_orders_considered": len(local_refs),
        "results": rows,
    }
