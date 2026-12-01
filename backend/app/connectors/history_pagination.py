"""Read-only integrity checks across captured Practice history pages."""
from __future__ import annotations

import hashlib
import json
from typing import Any, Iterable, Mapping


def _canonical_digest(value: Any) -> str:
    raw = json.dumps(value, sort_keys=True, separators=(",", ":"), ensure_ascii=False, allow_nan=False)
    return hashlib.sha256(raw.encode("utf-8")).hexdigest()


def _read_path(value: Any, path: str) -> Any:
    current = value
    for part in path.split("."):
        if not part or not isinstance(current, Mapping) or part not in current:
            return None
        current = current[part]
    return current


def audit_history_pages(
    captures: Iterable[Any],
    *,
    broker_order_id_path: str,
) -> dict[str, Any]:
    """Check page continuity, capture hashes, and duplicate broker IDs.

    A short page marks the end of the available result set. A full final page
    is deliberately considered incomplete because another page may exist.
    """
    rows = list(captures)
    base = {
        "read_only": True,
        "orders_mutated": False,
        "learning_eligible": False,
        "broker_calls_made": False,
        "page_count": len(rows),
    }
    if not rows:
        return {**base, "status": "BLOCKED_NO_PAGES", "issues": ["NO_CAPTURE_PAGES"], "pages": [], "duplicates": []}
    if not isinstance(broker_order_id_path, str) or not broker_order_id_path.strip():
        return {**base, "status": "BLOCKED_MAPPING_REQUIRED", "issues": ["BROKER_ORDER_ID_MAPPING_REQUIRED"], "pages": [], "duplicates": []}

    pages = sorted(rows, key=lambda row: (row.requested_offset, row.capture_id))
    first = pages[0]
    limit = first.requested_limit
    instrument = first.instrument_filter
    issues: list[str] = []
    page_reports: list[dict[str, Any]] = []
    seen_ids: dict[str, tuple[str, int]] = {}
    expected_offset = first.requested_offset
    terminal_short_page = False

    for index, page in enumerate(pages):
        page_issues: list[str] = []
        if page.account_type != "PRACTICE":
            page_issues.append("NON_PRACTICE_CAPTURE")
        if page.requested_limit != limit:
            page_issues.append("PAGE_LIMIT_MISMATCH")
        if page.instrument_filter != instrument:
            page_issues.append("PAGE_INSTRUMENT_FILTER_MISMATCH")
        if page.requested_offset != expected_offset:
            page_issues.append("PAGINATION_OFFSET_GAP_OR_OVERLAP")
        try:
            raw = json.loads(page.raw_payload_json)
            digest = _canonical_digest(raw)
        except (TypeError, ValueError, json.JSONDecodeError):
            raw, digest = None, ""
            page_issues.append("CAPTURE_PAYLOAD_INVALID")
        if digest != page.payload_sha256:
            page_issues.append("CAPTURE_PAYLOAD_DIGEST_MISMATCH")
        records = raw if isinstance(raw, list) else ([raw] if isinstance(raw, dict) else [])
        if len(records) != page.record_count:
            page_issues.append("CAPTURE_RECORD_COUNT_MISMATCH")

        for record_index, record in enumerate(records):
            raw_id = _read_path(record, broker_order_id_path)
            broker_id = str(raw_id).strip() if raw_id is not None else ""
            if not broker_id:
                page_issues.append("BROKER_ORDER_ID_MISSING")
                continue
            if broker_id in seen_ids:
                previous_capture, previous_index = seen_ids[broker_id]
                page_issues.append("DUPLICATE_BROKER_ORDER_ID_ACROSS_PAGES")
            else:
                seen_ids[broker_id] = (page.capture_id, record_index)

        is_last = index == len(pages) - 1
        if len(records) < limit:
            terminal_short_page = True
            if not is_last:
                page_issues.append("PAGE_EXISTS_AFTER_TERMINAL_SHORT_PAGE")
        elif len(records) > limit:
            page_issues.append("PAGE_EXCEEDS_REQUESTED_LIMIT")

        if not page_issues:
            page_status = "PASSED"
        else:
            page_status = "BLOCKED"
            issues.extend(page_issues)
        page_reports.append({
            "capture_id": page.capture_id,
            "offset": page.requested_offset,
            "limit": page.requested_limit,
            "record_count": len(records),
            "status": page_status,
            "issues": sorted(set(page_issues)),
        })
        expected_offset = page.requested_offset + limit

    if not terminal_short_page:
        issues.append("TERMINAL_PAGE_NOT_CONFIRMED")
    duplicate_ids = [
        {"broker_order_id": broker_id, "first_capture_id": first_seen[0], "first_record_index": first_seen[1]}
        for broker_id, first_seen in seen_ids.items()
        if sum(
            1 for page in pages
            for record in (
                json.loads(page.raw_payload_json)
                if isinstance(json.loads(page.raw_payload_json), list)
                else [json.loads(page.raw_payload_json)]
            )
            if str(_read_path(record, broker_order_id_path) or "").strip() == broker_id
        ) > 1
    ]
    if duplicate_ids:
        issues.append("DUPLICATE_BROKER_ORDER_ID_ACROSS_PAGES")
    return {
        **base,
        "status": "PAGINATION_COMPLETE_READ_ONLY" if not issues else "PAGINATION_REVIEW_REQUIRED",
        "issues": sorted(set(issues)),
        "pages": page_reports,
        "unique_broker_order_ids": len(seen_ids),
        "duplicates": duplicate_ids,
        "terminal_short_page_confirmed": terminal_short_page,
    }
