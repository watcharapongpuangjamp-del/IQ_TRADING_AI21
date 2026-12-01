"""Workflow orchestration for local Practice history validation.

This module reports each stage explicitly. It never calls the broker, mutates
orders, admits learning data, or starts model training.
"""
from __future__ import annotations

from typing import Any


def build_history_workflow_report(reconciliation_report: dict[str, Any]) -> dict[str, Any]:
    status = reconciliation_report.get("status", "BLOCKED_UNKNOWN")
    completed = status == "COMPLETED_READ_ONLY"
    blocked_map = {
        "REJECTED_NON_PRACTICE_CAPTURE": ("practice_capture", "PRACTICE_CAPTURE_REQUIRED"),
        "BLOCKED_MAPPING_EVIDENCE_REQUIRED": ("mapping_evidence", "MAPPING_EVIDENCE_REQUIRED"),
        "BLOCKED_MAPPING_NOT_APPROVED": ("mapping_evidence", "MAPPING_SNAPSHOT_NOT_APPROVED"),
        "BLOCKED_EVIDENCE_INTEGRITY": ("evidence_integrity", "EVIDENCE_DIGEST_MISMATCH"),
        "BLOCKED_SCHEMA_PROFILE_MISMATCH": ("schema_binding", "EVIDENCE_SCHEMA_PROFILE_MISMATCH"),
        "BLOCKED_INVALID_EVIDENCE_SNAPSHOT": ("mapping_evidence", "EVIDENCE_SNAPSHOT_INVALID"),
        "BLOCKED_MAPPING_REVIEW": ("mapping_review", "MAPPING_REVIEW_FAILED"),
        "BLOCKED_CAPTURE_INVALID": ("capture_validation", "CAPTURE_PAYLOAD_INVALID"),
    }
    blocked_stage, blocked_reason = blocked_map.get(status, (None, None))
    results = reconciliation_report.get("results", [])
    validation_failures = sum(1 for item in results if item.get("validation_valid") is False)
    stages = [
        {"stage": "practice_capture", "status": "PASSED" if status != "REJECTED_NON_PRACTICE_CAPTURE" else "BLOCKED"},
        {"stage": "mapping_evidence", "status": "BLOCKED" if blocked_stage == "mapping_evidence" else ("PASSED" if completed else "NOT_REACHED")},
        {"stage": "evidence_integrity", "status": "BLOCKED" if blocked_stage == "evidence_integrity" else ("PASSED" if completed else "NOT_REACHED")},
        {"stage": "schema_binding", "status": "BLOCKED" if blocked_stage == "schema_binding" else ("PASSED" if completed else "NOT_REACHED")},
        {"stage": "mapping_review", "status": "BLOCKED" if blocked_stage == "mapping_review" else ("PASSED" if completed else "NOT_REACHED")},
        {"stage": "capture_validation", "status": "BLOCKED" if blocked_stage == "capture_validation" else ("REVIEW_REQUIRED" if completed and validation_failures else ("PASSED" if completed else "NOT_REACHED"))},
        {"stage": "order_reconciliation", "status": "PASSED" if completed else "NOT_REACHED"},
        {"stage": "local_audit_persistence", "status": "PENDING"},
        {"stage": "learning_admission", "status": "DISABLED"},
    ]
    identity_matches = sum(1 for item in results if item.get("identity_matched"))
    result_statuses = [str(item.get("status", "")) for item in results]
    mismatches = sum(1 for value in result_statuses if "MISMATCH" in value)
    unmatched_broker_records = sum(1 for value in result_statuses if value == "UNMATCHED_BROKER_RECORD")
    duplicate_or_ambiguous = sum(1 for value in result_statuses if value in {
        "DUPLICATE_BROKER_ID", "AMBIGUOUS_LOCAL_ID", "DUPLICATE_LOCAL_MATCH"
    })
    local_orders_missing_from_page = sum(1 for value in result_statuses if value == "LOCAL_ORDER_NOT_IN_HISTORY")
    return {
        "workflow_id": reconciliation_report.get("batch_id"),
        "capture_id": reconciliation_report.get("capture_id"),
        "evidence_id": reconciliation_report.get("evidence_id"),
        "status": ("COMPLETED_WITH_VALIDATION_ISSUES" if validation_failures else "COMPLETED_READ_ONLY") if completed else "BLOCKED",
        "blocked_stage": blocked_stage,
        "blocked_reason": blocked_reason,
        "stages": stages,
        "summary": {
            "result_count": len(results),
            "identity_matches": identity_matches,
            "mismatches": mismatches,
            "unmatched_broker_records": unmatched_broker_records,
            "duplicate_or_ambiguous": duplicate_or_ambiguous,
            "local_orders_missing_from_page": local_orders_missing_from_page,
            "validation_failures": validation_failures,
        },
        "read_only": True,
        "orders_mutated": False,
        "learning_eligible": False,
        "model_training_started": False,
    }
