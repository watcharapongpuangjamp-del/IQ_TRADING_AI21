from app.connectors.history_mapping import HistoryFieldMapping
from app.connectors.history_mapping_review import FieldEvidence, review_history_mapping


def profile(*paths):
    return {"fields": [{"path": path} for path in paths]}


def ev(path, semantic, unit, *, approved=True, source="official-docs#history", reviewer="operator"):
    return FieldEvidence(path, semantic, unit, source, reviewer, approved)


def test_review_accepts_only_observed_paths_with_explicit_evidence():
    mapping = HistoryFieldMapping(
        order_id="id",
        instrument="symbol",
        opened_at_ms="open_time",
        expiry_at_ms="expiry_time",
    )
    evidence = [
        ev("id", "broker_order_id", "identifier"),
        ev("symbol", "instrument", "symbol"),
        ev("open_time", "opened_at", "unix_ms"),
        ev("expiry_time", "actual_expiry_at", "unix_ms"),
    ]
    result = review_history_mapping(
        mapping, evidence, profile("id", "symbol", "open_time", "expiry_time")
    )
    assert result.accepted
    assert result.mapping == mapping
    assert len(result.reviewed_fields) == 4


def test_review_rejects_unobserved_path():
    mapping = HistoryFieldMapping("id", "symbol")
    result = review_history_mapping(
        mapping,
        [ev("id", "broker_order_id", "identifier"), ev("symbol", "instrument", "symbol")],
        profile("id"),
    )
    assert not result.accepted
    assert "INSTRUMENT_PATH_NOT_IN_PROFILE" in result.issues
    assert result.mapping is None


def test_review_rejects_missing_or_unapproved_semantics():
    mapping = HistoryFieldMapping("id", "symbol", opened_at_ms="open_time")
    evidence = [
        ev("id", "broker_order_id", "identifier"),
        ev("symbol", "instrument", "symbol"),
        ev("open_time", "opened_at", "unix_ms", approved=False),
    ]
    result = review_history_mapping(mapping, evidence, profile("id", "symbol", "open_time"))
    assert not result.accepted
    assert "OPENED_AT_MS_EVIDENCE_NOT_APPROVED" in result.issues


def test_review_rejects_missing_required_mapping():
    mapping = HistoryFieldMapping("", "symbol")
    result = review_history_mapping(
        mapping,
        [ev("symbol", "instrument", "symbol")],
        profile("symbol"),
    )
    assert not result.accepted
    assert "ORDER_ID_MAPPING_REQUIRED" in result.issues



def test_review_rejects_conflicting_semantics_even_with_an_approved_row():
    mapping = HistoryFieldMapping("id", "symbol")
    evidence = [
        ev("id", "broker_order_id", "identifier"),
        ev("id", "opened_at", "unix_ms"),
        ev("symbol", "instrument", "symbol"),
    ]
    result = review_history_mapping(mapping, evidence, profile("id", "symbol"))
    assert not result.accepted
    assert "ORDER_ID_EVIDENCE_CONFLICT" in result.issues
    assert result.mapping is None


def test_review_rejects_mixed_approval_records_for_same_field():
    mapping = HistoryFieldMapping("id", "symbol")
    evidence = [
        ev("id", "broker_order_id", "identifier", approved=True),
        ev("id", "broker_order_id", "identifier", approved=False),
        ev("symbol", "instrument", "symbol"),
    ]
    result = review_history_mapping(mapping, evidence, profile("id", "symbol"))
    assert not result.accepted
    assert "ORDER_ID_EVIDENCE_NOT_APPROVED" in result.issues



def test_review_rejects_malformed_provenance_without_raising():
    mapping = HistoryFieldMapping("id", "symbol")
    evidence = [
        FieldEvidence("id", "broker_order_id", "identifier", None, "operator", True),
        ev("symbol", "instrument", "symbol"),
    ]
    result = review_history_mapping(mapping, evidence, profile("id", "symbol"))
    assert not result.accepted
    assert "ORDER_ID_EVIDENCE_NOT_APPROVED" in result.issues
