from app.connectors.history_schema import profile_history_payload

def test_profile_reports_types_and_candidates_without_values():
    result = profile_history_payload([{"order_id":"secret","symbol":"EURUSD","open_time":1000,"expiry_time":61000}])
    assert result["record_count"] == 1
    assert "order_id" in result["candidate_identifier_fields"]
    assert "expiry_time" in result["candidate_expiry_fields"]
    assert result["schema_verified"] is False
    assert "secret" not in str(result)

def test_profile_handles_unknown_payload():
    result = profile_history_payload(None)
    assert result["record_count"] == 0
    assert result["fields"] == []
    assert result["expiry_confirmation_available"] is False
