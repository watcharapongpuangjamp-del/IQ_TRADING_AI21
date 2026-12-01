from app.connectors.history_mapping import HistoryFieldMapping, normalize_history_record
from app.connectors.history_reconciliation import LocalOrderReference, reconcile_history

def local():
    return LocalOrderReference("local-1","broker-1","EURUSD-OTC",60,60)

def norm(record):
    mapping=HistoryFieldMapping("id","symbol",opened_at_ms="open",expiry_at_ms="expiry")
    return normalize_history_record(record,mapping)

def test_identity_instrument_and_expiry_match_never_enable_learning():
    result=reconcile_history([local()],[norm({"id":"broker-1","symbol":"EURUSD-OTC","open":100000,"expiry":160000})])[0]
    assert result.status == "IDENTITY_INSTRUMENT_EXPIRY_MATCHED"
    assert result.identity_matched and result.instrument_matched and result.expiry_matched
    assert result.learning_eligible is False

def test_instrument_mismatch_is_flagged():
    result=reconcile_history([local()],[norm({"id":"broker-1","symbol":"GBPUSD","open":100000,"expiry":160000})])[0]
    assert result.status == "INSTRUMENT_MISMATCH"
    assert result.learning_eligible is False

def test_expiry_mismatch_is_flagged():
    result=reconcile_history([local()],[norm({"id":"broker-1","symbol":"EURUSD-OTC","open":100000,"expiry":400000})])[0]
    assert result.status == "EXPIRY_MISMATCH"
    assert result.learning_eligible is False

def test_duplicate_broker_id_is_flagged():
    record=norm({"id":"broker-1","symbol":"EURUSD-OTC","open":100000,"expiry":160000})
    results=reconcile_history([local()],[record,record])
    assert results[1].status == "DUPLICATE_BROKER_ID"
