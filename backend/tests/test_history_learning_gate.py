from app.connectors.history_learning_gate import evaluate_history_learning_gate
from app.connectors.history_mapping import HistoryFieldMapping
from app.connectors.history_mapping_review import MappingReviewResult
from app.connectors.history_reconciliation import ReconciliationResult
from app.connectors.history_validation import HistoryValidationResult


def valid_inputs():
    validation = HistoryValidationResult(
        valid=True, identity_complete=True, instrument_complete=True,
        timestamps_consistent=True, expiry_evidence_present=True,
        learning_eligible=False, issues=(),
    )
    reconciliation = ReconciliationResult(
        local_order_id="local-1", broker_order_id="broker-1",
        status="IDENTITY_INSTRUMENT_EXPIRY_MATCHED",
        identity_matched=True, instrument_matched=True, expiry_matched=True,
        learning_eligible=False, reason="all mapped fields match",
    )
    mapping_review = MappingReviewResult(
        accepted=True, issues=(), reviewed_fields=("id", "symbol"),
        mapping=HistoryFieldMapping(order_id="id", instrument="symbol"),
    )
    return validation, reconciliation, mapping_review


def test_defaults_fail_closed_even_when_structural_checks_pass():
    validation, reconciliation, review = valid_inputs()
    decision = evaluate_history_learning_gate(
        validation=validation, reconciliation=reconciliation,
        mapping_review=review, evidence_id="hme-1",
    )
    assert decision.eligible_for_candidate_dataset is False
    assert decision.learning_eligible is False
    assert "BROKER_FIELD_SEMANTICS_NOT_INDEPENDENTLY_VERIFIED" in decision.issues
    assert "DATASET_ADMISSION_NOT_APPROVED" in decision.issues


def test_all_independent_approvals_allow_candidate_dataset_only():
    validation, reconciliation, review = valid_inputs()
    decision = evaluate_history_learning_gate(
        validation=validation, reconciliation=reconciliation,
        mapping_review=review, evidence_id="hme-1",
        semantic_verification_approved=True,
        dataset_admission_approved=True,
    )
    assert decision.eligible_for_candidate_dataset is True
    assert decision.learning_eligible is False


def test_missing_evidence_blocks_admission():
    validation, reconciliation, review = valid_inputs()
    decision = evaluate_history_learning_gate(
        validation=validation, reconciliation=reconciliation,
        mapping_review=review, evidence_id=None,
        semantic_verification_approved=True,
        dataset_admission_approved=True,
    )
    assert decision.eligible_for_candidate_dataset is False
    assert "MAPPING_EVIDENCE_REFERENCE_MISSING" in decision.issues


def test_unmatched_expiry_blocks_admission():
    validation, reconciliation, review = valid_inputs()
    reconciliation = ReconciliationResult(
        local_order_id="local-1", broker_order_id="broker-1",
        status="IDENTITY_MATCHED_EXPIRY_PENDING",
        identity_matched=True, instrument_matched=True, expiry_matched=None,
        learning_eligible=False, reason="expiry pending",
    )
    decision = evaluate_history_learning_gate(
        validation=validation, reconciliation=reconciliation,
        mapping_review=review, evidence_id="hme-1",
        semantic_verification_approved=True,
        dataset_admission_approved=True,
    )
    assert decision.eligible_for_candidate_dataset is False
    assert "RECONCILIATION_NOT_FULLY_MATCHED" in decision.issues


def test_invalid_validation_blocks_admission():
    validation, reconciliation, review = valid_inputs()
    validation = HistoryValidationResult(
        valid=False, identity_complete=True, instrument_complete=True,
        timestamps_consistent=False, expiry_evidence_present=False,
        learning_eligible=False, issues=("EXPIRY_EVIDENCE_INCOMPLETE",),
    )
    decision = evaluate_history_learning_gate(
        validation=validation, reconciliation=reconciliation,
        mapping_review=review, evidence_id="hme-1",
        semantic_verification_approved=True,
        dataset_admission_approved=True,
    )
    assert decision.eligible_for_candidate_dataset is False
    assert "HISTORY_VALIDATION_FAILED" in decision.issues


def test_learning_flag_is_never_enabled():
    validation, reconciliation, review = valid_inputs()
    decision = evaluate_history_learning_gate(
        validation=validation, reconciliation=reconciliation,
        mapping_review=review, evidence_id="hme-1",
        semantic_verification_approved=True,
        dataset_admission_approved=True,
    )
    assert decision.learning_eligible is False
