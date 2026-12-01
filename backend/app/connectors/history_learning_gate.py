"""Fail-closed gate for candidate learning data from broker history.

This gate never trains or promotes a model. It only decides whether a record
may enter a separately governed candidate dataset. All external semantic and
review attestations default to false.
"""
from __future__ import annotations

from dataclasses import dataclass

from app.connectors.history_mapping_review import MappingReviewResult
from app.connectors.history_reconciliation import ReconciliationResult
from app.connectors.history_validation import HistoryValidationResult


@dataclass(frozen=True)
class LearningGateDecision:
    eligible_for_candidate_dataset: bool
    learning_eligible: bool
    issues: tuple[str, ...]


def evaluate_history_learning_gate(
    *,
    validation: HistoryValidationResult,
    reconciliation: ReconciliationResult,
    mapping_review: MappingReviewResult,
    evidence_id: str | None,
    semantic_verification_approved: bool = False,
    dataset_admission_approved: bool = False,
) -> LearningGateDecision:
    """Fail closed unless every independent gate is explicitly satisfied."""
    issues: list[str] = []

    if not validation.valid:
        issues.append("HISTORY_VALIDATION_FAILED")
    if not validation.identity_complete or not validation.instrument_complete:
        issues.append("HISTORY_IDENTITY_INCOMPLETE")
    if not validation.timestamps_consistent or not validation.expiry_evidence_present:
        issues.append("HISTORY_EXPIRY_EVIDENCE_INCOMPLETE")
    if not mapping_review.accepted or mapping_review.mapping is None:
        issues.append("MAPPING_REVIEW_NOT_ACCEPTED")
    if not evidence_id or not evidence_id.strip():
        issues.append("MAPPING_EVIDENCE_REFERENCE_MISSING")
    if reconciliation.status != "IDENTITY_INSTRUMENT_EXPIRY_MATCHED":
        issues.append("RECONCILIATION_NOT_FULLY_MATCHED")
    if not reconciliation.identity_matched or not reconciliation.instrument_matched:
        issues.append("RECONCILIATION_IDENTITY_OR_INSTRUMENT_MISMATCH")
    if reconciliation.expiry_matched is not True:
        issues.append("RECONCILIATION_EXPIRY_NOT_CONFIRMED")
    if reconciliation.learning_eligible:
        issues.append("UPSTREAM_RECONCILIATION_FLAG_INVALID")
    if not semantic_verification_approved:
        issues.append("BROKER_FIELD_SEMANTICS_NOT_INDEPENDENTLY_VERIFIED")
    if not dataset_admission_approved:
        issues.append("DATASET_ADMISSION_NOT_APPROVED")

    eligible = not issues
    # This result is only admission to a candidate dataset, never direct
    # authorization to train, deploy, or promote a model.
    return LearningGateDecision(
        eligible_for_candidate_dataset=eligible,
        learning_eligible=False,
        issues=tuple(issues),
    )
