from app.connectors.history_mapping import HistoryFieldMapping, normalize_history_record

def test_mapping_fails_closed_without_operator_mapping():
    result = normalize_history_record({"id":"x","symbol":"EURUSD"})
    assert result.mapping_applied is False
    assert result.broker_order_id is None
    assert result.expiry_evidence_complete is False

def test_explicit_mapping_derives_exact_duration():
    mapping = HistoryFieldMapping("id","symbol",opened_at_ms="open",expiry_at_ms="expiry")
    result = normalize_history_record({"id":"x","symbol":"EURUSD","open":1000,"expiry":61000},mapping)
    assert result.broker_order_id == "x"
    assert result.broker_confirmed_expiry_seconds == 60
    assert result.expiry_evidence_complete is True

def test_close_or_settlement_field_is_not_guessed():
    mapping = HistoryFieldMapping("id","symbol",settlement_at_ms="close_time")
    result = normalize_history_record({"id":"x","symbol":"EURUSD","close_time":9000},mapping)
    assert result.broker_confirmed_expiry_seconds is None
    assert result.expiry_evidence_complete is False
