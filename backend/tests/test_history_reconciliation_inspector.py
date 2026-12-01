import json
from types import SimpleNamespace

from app.connectors.history_reconciliation_inspector import build_capture_reconciliation


def capture():
    raw = [{"oid": "br-1", "asset": "EURUSD-OTC", "opened": 100000, "expired": 160000}]
    profile = {"fields": [{"path": key} for key in ("oid", "asset", "opened", "expired")]}
    return SimpleNamespace(
        capture_id="phc_test",
        account_type="PRACTICE",
        raw_payload_json=json.dumps(raw),
        schema_profile_json=json.dumps(profile),
    )


def snapshot(*, approved=True):
    mapping = {"order_id": "oid", "instrument": "asset", "opened_at_ms": "opened", "expiry_at_ms": "expired"}
    items = [
        {"field_path": "oid", "semantic": "broker_order_id", "unit": "identifier", "source_reference": "manual#order-id", "reviewed_by": "operator", "approved": True},
        {"field_path": "asset", "semantic": "instrument", "unit": "symbol", "source_reference": "manual#symbol", "reviewed_by": "operator", "approved": True},
        {"field_path": "opened", "semantic": "opened_at", "unit": "unix_ms", "source_reference": "manual#open-time", "reviewed_by": "operator", "approved": True},
        {"field_path": "expired", "semantic": "actual_expiry_at", "unit": "unix_ms", "source_reference": "manual#expiry-time", "reviewed_by": "operator", "approved": True},
    ]
    return SimpleNamespace(
        evidence_id="hme_test",
        approved=approved,
        mapping_json=json.dumps(mapping),
        evidence_json=json.dumps({"items": items}),
    )


def local_order(**overrides):
    values = dict(order_id="local-1", broker_order_id="br-1", instrument="EURUSD-OTC", expiry_seconds=60, mode="PRACTICE")
    values.update(overrides)
    return SimpleNamespace(**values)


def test_inspector_blocks_missing_mapping_snapshot():
    report = build_capture_reconciliation(capture=capture(), evidence_snapshot=None, local_orders=[])
    assert report["status"] == "BLOCKED_MAPPING_EVIDENCE_REQUIRED"
    assert report["learning_eligible"] is False
    assert report["orders_mutated"] is False


def test_inspector_blocks_unapproved_snapshot():
    report = build_capture_reconciliation(capture=capture(), evidence_snapshot=snapshot(approved=False), local_orders=[])
    assert report["status"] == "BLOCKED_MAPPING_NOT_APPROVED"
    assert report["results"] == []


def test_inspector_reconciles_exact_practice_order_read_only():
    report = build_capture_reconciliation(
        capture=capture(), evidence_snapshot=snapshot(), local_orders=[local_order()]
    )
    assert report["status"] == "COMPLETED_READ_ONLY"
    assert report["results"][0]["status"] == "IDENTITY_INSTRUMENT_EXPIRY_MATCHED"
    assert report["results"][0]["validation_valid"] is True
    assert report["results"][0]["learning_eligible"] is False
    assert report["orders_mutated"] is False


def test_inspector_ignores_non_practice_local_orders():
    report = build_capture_reconciliation(
        capture=capture(), evidence_snapshot=snapshot(), local_orders=[local_order(mode="LIVE")]
    )
    assert report["local_practice_orders_considered"] == 0
    assert report["results"][0]["status"] == "UNMATCHED_BROKER_RECORD"
    assert report["learning_eligible"] is False
