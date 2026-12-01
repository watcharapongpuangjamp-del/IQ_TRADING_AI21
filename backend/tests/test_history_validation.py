from app.connectors.history_mapping import HistoryFieldMapping, normalize_history_record
from app.connectors.history_validation import validate_history_record, validate_history_records


def mapped(payload):
    mapping = HistoryFieldMapping(
        order_id="id",
        instrument="symbol",
        opened_at_ms="open_ms",
        expiry_at_ms="expiry_ms",
        settlement_at_ms="settled_ms",
    )
    return normalize_history_record(payload, mapping)


def test_consistent_record_passes_structural_validation_but_not_learning():
    record = mapped({
        "id": "practice-1",
        "symbol": "EURUSD-OTC",
        "open_ms": 1_700_000_000_000,
        "expiry_ms": 1_700_000_060_000,
        "settled_ms": 1_700_000_061_000,
    })
    result = validate_history_record(record)
    assert result.valid
    assert result.identity_complete
    assert result.instrument_complete
    assert result.timestamps_consistent
    assert result.expiry_evidence_present
    assert result.learning_eligible is False


def test_expiry_before_open_is_rejected():
    record = mapped({
        "id": "practice-1",
        "symbol": "EURUSD-OTC",
        "open_ms": 1_700_000_060_000,
        "expiry_ms": 1_700_000_000_000,
        "settled_ms": 1_700_000_061_000,
    })
    result = validate_history_record(record)
    assert not result.valid
    assert "EXPIRY_NOT_AFTER_OPEN" in result.issues
    assert result.learning_eligible is False


def test_settlement_before_expiry_is_rejected():
    record = mapped({
        "id": "practice-1",
        "symbol": "EURUSD-OTC",
        "open_ms": 1_700_000_000_000,
        "expiry_ms": 1_700_000_060_000,
        "settled_ms": 1_700_000_059_000,
    })
    result = validate_history_record(record)
    assert not result.valid
    assert "SETTLEMENT_BEFORE_EXPIRY" in result.issues


def test_missing_mapping_fails_closed():
    record = normalize_history_record({"id": "practice-1", "symbol": "EURUSD-OTC"})
    result = validate_history_record(record)
    assert not result.valid
    assert "FIELD_MAPPING_NOT_APPLIED" in result.issues
    assert result.learning_eligible is False


def test_batch_validation_preserves_record_count():
    records = [
        mapped({"id": "a", "symbol": "EURUSD-OTC", "open_ms": 1000, "expiry_ms": 61000}),
        mapped({"id": "b", "symbol": "EURUSD-OTC", "open_ms": 2000, "expiry_ms": 1000}),
    ]
    assert len(validate_history_records(records)) == 2
