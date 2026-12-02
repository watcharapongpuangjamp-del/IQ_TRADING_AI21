import hashlib
import json
from types import SimpleNamespace

from app.connectors.history_reconciliation_inspector import build_capture_reconciliation


def capture():
    raw = [{"oid": "br-1", "asset": "EURUSD-OTC", "opened": 100000, "expired": 160000}]
    profile = {"fields": [{"path": key} for key in ("oid", "asset", "opened", "expired")]}
    payload_json = json.dumps(raw, sort_keys=True, separators=(",", ":"), ensure_ascii=False)
    return SimpleNamespace(
        capture_id="phc_test",
        payload_sha256=hashlib.sha256(payload_json.encode("utf-8")).hexdigest(),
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
    evidence_data = {"items": items, "reviewer": "operator", "approved": approved, "source_version": "docs-v1"}
    profile = json.loads(capture().schema_profile_json)
    digest_input = json.dumps({
        "schema_profile": profile,
        "mapping": mapping,
        "evidence": items,
        "reviewer": "operator",
        "approved": approved,
        "source_version": "docs-v1",
    }, sort_keys=True, separators=(",", ":"), ensure_ascii=False)
    return SimpleNamespace(
        evidence_id="hme_test",
        approved=approved,
        mapping_json=json.dumps(mapping),
        schema_profile_json=json.dumps(profile),
        evidence_json=json.dumps(evidence_data),
        evidence_sha256=hashlib.sha256(digest_input.encode("utf-8")).hexdigest(),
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



def test_inspector_rejects_tampered_evidence_snapshot():
    evidence = snapshot()
    evidence.mapping_json = json.dumps({"order_id": "other", "instrument": "asset"})
    report = build_capture_reconciliation(capture=capture(), evidence_snapshot=evidence, local_orders=[local_order()])
    assert report["status"] == "BLOCKED_EVIDENCE_INTEGRITY"
    assert report["results"] == []


def test_inspector_rejects_evidence_from_another_schema_profile():
    evidence = snapshot()
    foreign_profile = {"fields": [{"path": "different"}]}
    evidence.schema_profile_json = json.dumps(foreign_profile)
    evidence_data = json.loads(evidence.evidence_json)
    digest_input = json.dumps({
        "schema_profile": foreign_profile,
        "mapping": json.loads(evidence.mapping_json),
        "evidence": evidence_data["items"],
        "reviewer": evidence_data["reviewer"],
        "approved": evidence_data["approved"],
        "source_version": evidence_data["source_version"],
    }, sort_keys=True, separators=(",", ":"), ensure_ascii=False)
    evidence.evidence_sha256 = hashlib.sha256(digest_input.encode("utf-8")).hexdigest()
    report = build_capture_reconciliation(capture=capture(), evidence_snapshot=evidence, local_orders=[local_order()])
    assert report["status"] == "BLOCKED_SCHEMA_PROFILE_MISMATCH"
    assert report["results"] == []



def test_inspector_blocks_tampered_capture_payload():
    item = capture()
    item.raw_payload_json = json.dumps([{"oid": "changed"}])
    report = build_capture_reconciliation(capture=item, evidence_snapshot=snapshot(), local_orders=[local_order()])
    assert report["status"] == "BLOCKED_CAPTURE_INTEGRITY"
    assert report["results"] == []


def test_inspector_blocks_conflicting_approval_flags():
    evidence = snapshot(approved=True)
    evidence_data = json.loads(evidence.evidence_json)
    evidence_data["approved"] = False
    evidence.evidence_json = json.dumps(evidence_data)
    report = build_capture_reconciliation(capture=capture(), evidence_snapshot=evidence, local_orders=[local_order()])
    assert report["status"] == "BLOCKED_EVIDENCE_INTEGRITY"
    assert report["issues"] == ["EVIDENCE_APPROVAL_STATE_MISMATCH"]


def test_validation_is_attached_by_broker_id_not_result_position():
    item = capture()
    raw = json.loads(item.raw_payload_json)
    raw.append({"oid": "br-2", "asset": "EURUSD-OTC", "opened": 100000, "expired": 100000})
    item.raw_payload_json = json.dumps(raw)
    item.payload_sha256 = hashlib.sha256(
        json.dumps(raw, sort_keys=True, separators=(",", ":"), ensure_ascii=False).encode("utf-8")
    ).hexdigest()
    report = build_capture_reconciliation(
        capture=item,
        evidence_snapshot=snapshot(),
        local_orders=[local_order(order_id="local-1", broker_order_id="br-1")],
    )
    by_broker = {row["broker_order_id"]: row for row in report["results"]}
    assert by_broker["br-1"]["validation_valid"] is True
    assert by_broker["br-2"]["validation_valid"] is False
    assert by_broker["br-2"]["validation_issues"] == ["EXPIRY_NOT_AFTER_OPEN"]



def test_duplicate_broker_ids_keep_each_records_own_validation():
    item = capture()
    raw = json.loads(item.raw_payload_json)
    # Same broker identity, but internally inconsistent expiry timestamps.
    raw.append({
        "oid": "br-1",
        "asset": "EURUSD-OTC",
        "opened": 100000,
        "expired": 100000,
    })
    item.raw_payload_json = json.dumps(raw)
    item.payload_sha256 = hashlib.sha256(
        json.dumps(raw, sort_keys=True, separators=(",", ":"), ensure_ascii=False).encode("utf-8")
    ).hexdigest()

    report = build_capture_reconciliation(
        capture=item,
        evidence_snapshot=snapshot(),
        local_orders=[local_order()],
    )

    assert report["results"][0]["status"] == "IDENTITY_INSTRUMENT_EXPIRY_MATCHED"
    assert report["results"][0]["validation_valid"] is True
    assert report["results"][1]["status"] == "DUPLICATE_BROKER_ID"
    assert report["results"][1]["validation_valid"] is False
    assert report["results"][1]["validation_issues"] == ["EXPIRY_NOT_AFTER_OPEN"]
    assert all(row["learning_eligible"] is False for row in report["results"])
