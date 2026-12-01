import hashlib
import json
from types import SimpleNamespace

from app.connectors.history_pagination import audit_history_pages


def page(offset, records, *, limit=2, instrument="EURUSD-OTC", account="PRACTICE", capture_id=None):
    payload = json.dumps(records, sort_keys=True, separators=(",", ":"), ensure_ascii=False)
    return SimpleNamespace(
        capture_id=capture_id or f"phc_{offset}",
        account_type=account,
        requested_limit=limit,
        requested_offset=offset,
        instrument_filter=instrument,
        raw_payload_json=payload,
        payload_sha256=hashlib.sha256(payload.encode("utf-8")).hexdigest(),
        record_count=len(records),
    )


def test_contiguous_pages_with_terminal_short_page_are_complete():
    report = audit_history_pages([
        page(0, [{"oid": "a"}, {"oid": "b"}]),
        page(2, [{"oid": "c"}]),
    ], broker_order_id_path="oid")
    assert report["status"] == "PAGINATION_COMPLETE_READ_ONLY"
    assert report["unique_broker_order_ids"] == 3
    assert report["terminal_short_page_confirmed"] is True
    assert report["learning_eligible"] is False


def test_full_last_page_is_not_assumed_to_be_complete():
    report = audit_history_pages([page(0, [{"oid": "a"}, {"oid": "b"}])], broker_order_id_path="oid")
    assert report["status"] == "PAGINATION_REVIEW_REQUIRED"
    assert "TERMINAL_PAGE_NOT_CONFIRMED" in report["issues"]


def test_offset_gap_is_reported():
    report = audit_history_pages([
        page(0, [{"oid": "a"}, {"oid": "b"}]),
        page(4, [{"oid": "c"}]),
    ], broker_order_id_path="oid")
    assert "PAGINATION_OFFSET_GAP_OR_OVERLAP" in report["issues"]


def test_duplicate_order_id_across_pages_is_reported():
    report = audit_history_pages([
        page(0, [{"oid": "a"}, {"oid": "b"}]),
        page(2, [{"oid": "b"}]),
    ], broker_order_id_path="oid")
    assert report["status"] == "PAGINATION_REVIEW_REQUIRED"
    assert report["duplicates"][0]["broker_order_id"] == "b"


def test_capture_payload_tampering_is_reported():
    first = page(0, [{"oid": "a"}])
    first.raw_payload_json = '[{"oid":"tampered"}]'
    report = audit_history_pages([first], broker_order_id_path="oid")
    assert "CAPTURE_PAYLOAD_DIGEST_MISMATCH" in report["issues"]


def test_pages_must_share_limit_and_instrument_filter():
    report = audit_history_pages([
        page(0, [{"oid": "a"}, {"oid": "b"}]),
        page(2, [{"oid": "c"}], limit=3, instrument="GBPUSD-OTC"),
    ], broker_order_id_path="oid")
    assert "PAGE_LIMIT_MISMATCH" in report["issues"]
    assert "PAGE_INSTRUMENT_FILTER_MISMATCH" in report["issues"]


def test_missing_broker_identity_is_reported():
    report = audit_history_pages([page(0, [{"other": "x"}])], broker_order_id_path="oid")
    assert "BROKER_ORDER_ID_MISSING" in report["issues"]
