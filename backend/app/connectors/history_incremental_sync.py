"""Planning and checkpointing for incremental Practice history scans."""
from __future__ import annotations

import json
from datetime import datetime, timezone
from typing import Any, Mapping

from sqlalchemy.orm import Session

from app.models import PracticeHistorySyncStateModel


def make_sync_key(instrument_filter: str | None) -> str:
    return f"PRACTICE::{instrument_filter or '*'}"


def build_incremental_sync_plan(
    state: PracticeHistorySyncStateModel | None,
    *,
    page_limit: int,
    instrument_filter: str | None,
    max_pages: int = 10,
) -> dict[str, Any]:
    if isinstance(page_limit, bool) or not isinstance(page_limit, int) or not 1 <= page_limit <= 100:
        raise ValueError("page_limit must be between 1 and 100")
    if isinstance(max_pages, bool) or not isinstance(max_pages, int) or not 1 <= max_pages <= 50:
        raise ValueError("max_pages must be between 1 and 50")
    if state is not None and (
        state.account_type != "PRACTICE"
        or state.instrument_filter != instrument_filter
        or state.page_limit != page_limit
    ):
        raise ValueError("Sync checkpoint scope differs; start a new checkpoint scope.")
    known_ids = json.loads(state.recent_broker_ids_json) if state else []
    if not isinstance(known_ids, list) or any(not isinstance(item, str) for item in known_ids):
        raise ValueError("Stored sync checkpoint is invalid.")
    return {
        "sync_key": make_sync_key(instrument_filter),
        "account_type": "PRACTICE",
        "instrument_filter": instrument_filter,
        "page_limit": page_limit,
        "offsets": [index * page_limit for index in range(max_pages)],
        "known_broker_order_ids": known_ids,
        "stop_when_page_contains_only_known_ids": bool(known_ids),
        "refresh_from_offset": 0,
        "strategy": "OVERLAPPING_HEAD_SCAN",
        "note": "Re-scan from offset zero because new closed trades can shift offset-based history. Periodically perform a deeper scan for late-settled records.",
        "read_only": True,
        "broker_calls_made": False,
        "learning_eligible": False,
    }


def save_incremental_sync_checkpoint(
    db: Session,
    *,
    instrument_filter: str | None,
    page_limit: int,
    capture_id: str,
    payload_sha256: str,
    broker_order_ids: list[str],
) -> PracticeHistorySyncStateModel:
    if not capture_id or not payload_sha256:
        raise ValueError("A verified terminal capture is required.")
    if any(not isinstance(value, str) or not value.strip() for value in broker_order_ids):
        raise ValueError("Broker order IDs must be non-empty strings.")
    key = make_sync_key(instrument_filter)
    state = db.get(PracticeHistorySyncStateModel, key)
    previous = json.loads(state.recent_broker_ids_json) if state else []
    merged = list(dict.fromkeys([*broker_order_ids, *previous]))[:5000]
    if state is None:
        state = PracticeHistorySyncStateModel(
            sync_key=key,
            account_type="PRACTICE",
            instrument_filter=instrument_filter,
            page_limit=page_limit,
            recent_broker_ids_json=json.dumps(merged, ensure_ascii=False),
            last_capture_id=capture_id,
            last_payload_sha256=payload_sha256,
            last_completed_at=datetime.now(timezone.utc),
            updated_at=datetime.now(timezone.utc),
        )
        db.add(state)
    else:
        if state.account_type != "PRACTICE" or state.instrument_filter != instrument_filter or state.page_limit != page_limit:
            raise ValueError("Sync checkpoint scope differs.")
        state.recent_broker_ids_json = json.dumps(merged, ensure_ascii=False)
        state.last_capture_id = capture_id
        state.last_payload_sha256 = payload_sha256
        state.last_completed_at = datetime.now(timezone.utc)
        state.updated_at = datetime.now(timezone.utc)
    db.commit()
    db.refresh(state)
    return state
