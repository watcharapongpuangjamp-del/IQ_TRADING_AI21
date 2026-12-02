from app.connectors.history_workflow_orchestrator import build_history_workflow_report


def base(**overrides):
    value = {
        "batch_id": "hrb_test",
        "capture_id": "phc_test",
        "evidence_id": "hme_test",
        "status": "COMPLETED_READ_ONLY",
        "results": [
            {"status": "IDENTITY_INSTRUMENT_EXPIRY_MATCHED", "identity_matched": True, "validation_valid": True},
            {"status": "EXPIRY_MISMATCH", "identity_matched": True, "validation_valid": False},
        ],
        "read_only": True,
        "learning_eligible": False,
        "orders_mutated": False,
    }
    value.update(overrides)
    return value


def test_completed_workflow_reports_all_stages_and_safety_flags():
    report = build_history_workflow_report(base())
    assert report["status"] == "COMPLETED_WITH_VALIDATION_ISSUES"
    assert report["summary"] == {
        "result_count": 2,
        "identity_matches": 2,
        "mismatches": 1,
        "unmatched_broker_records": 0,
        "duplicate_or_ambiguous": 0,
        "local_orders_missing_from_page": 0,
        "validation_failures": 1,
    }
    assert report["stages"][5]["status"] == "REVIEW_REQUIRED"
    assert report["stages"][-1]["status"] == "DISABLED"
    assert report["read_only"] is True
    assert report["orders_mutated"] is False
    assert report["learning_eligible"] is False
    assert report["model_training_started"] is False


def test_blocked_mapping_review_stops_later_stages():
    report = build_history_workflow_report(base(
        status="BLOCKED_MAPPING_REVIEW",
        results=[],
    ))
    assert report["status"] == "BLOCKED"
    assert report["blocked_stage"] == "mapping_review"
    assert report["blocked_reason"] == "MAPPING_REVIEW_FAILED"
    assert report["stages"][5]["status"] == "NOT_REACHED"
    assert report["stages"][6]["status"] == "NOT_REACHED"
    assert report["stages"][-1]["status"] == "DISABLED"


def test_non_practice_capture_is_rejected_at_first_stage():
    report = build_history_workflow_report(base(
        status="REJECTED_NON_PRACTICE_CAPTURE",
        results=[],
    ))
    assert report["blocked_stage"] == "practice_capture"
    assert report["stages"][0]["status"] == "BLOCKED"



def test_missing_evidence_is_visible_as_blocking_stage():
    report = build_history_workflow_report(base(
        status="BLOCKED_MAPPING_EVIDENCE_REQUIRED",
        results=[],
    ))
    assert report["blocked_stage"] == "mapping_evidence"
    assert report["stages"][1]["status"] == "BLOCKED"
    assert report["stages"][2]["status"] == "NOT_REACHED"



def test_fully_valid_capture_reports_clean_completion():
    report = build_history_workflow_report(base(results=[
        {"status": "IDENTITY_INSTRUMENT_EXPIRY_MATCHED", "identity_matched": True, "validation_valid": True},
    ]))
    assert report["status"] == "COMPLETED_READ_ONLY"
    assert report["stages"][5]["status"] == "PASSED"



def test_workflow_summary_counts_duplicate_and_missing_page_records():
    report = build_history_workflow_report(base(results=[
        {"status": "DUPLICATE_BROKER_ID", "identity_matched": False, "validation_valid": False},
        {"status": "UNMATCHED_BROKER_RECORD", "identity_matched": False, "validation_valid": True},
        {"status": "LOCAL_ORDER_NOT_IN_HISTORY", "identity_matched": False, "validation_valid": None},
    ]))
    assert report["summary"]["duplicate_or_ambiguous"] == 1
    assert report["summary"]["unmatched_broker_records"] == 1
    assert report["summary"]["local_orders_missing_from_page"] == 1
