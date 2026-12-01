"""Conservative reconciliation; all outputs remain ineligible for learning."""
from __future__ import annotations
from dataclasses import dataclass
from typing import Iterable, Optional
from app.connectors.history_mapping import NormalizedHistoryRecord

@dataclass(frozen=True)
class LocalOrderReference:
    order_id: str
    broker_order_id: Optional[str]
    instrument: str
    requested_expiry_seconds: int
    submitted_expiry_seconds: Optional[int] = None

@dataclass(frozen=True)
class ReconciliationResult:
    local_order_id: Optional[str]
    broker_order_id: Optional[str]
    status: str
    identity_matched: bool
    instrument_matched: bool
    expiry_matched: Optional[bool]
    learning_eligible: bool
    reason: str

def reconcile_history(local_orders: Iterable[LocalOrderReference],
                      broker_records: Iterable[NormalizedHistoryRecord]) -> list[ReconciliationResult]:
    locals_list, records_list = list(local_orders), list(broker_records)
    by_id: dict[str, list[LocalOrderReference]] = {}
    for order in locals_list:
        if order.broker_order_id: by_id.setdefault(order.broker_order_id.strip(), []).append(order)
    output: list[ReconciliationResult] = []
    seen: set[str] = set()
    matched: set[str] = set()
    for record in records_list:
        broker_id = (record.broker_order_id or "").strip() or None
        if not record.mapping_applied or not broker_id:
            output.append(ReconciliationResult(None, broker_id, "UNMAPPED_OR_MISSING_ID", False, False, None, False,
                "No operator-mapped broker identity; no match attempted.")); continue
        if broker_id in seen:
            output.append(ReconciliationResult(None, broker_id, "DUPLICATE_BROKER_ID", False, False, None, False,
                "Repeated broker order ID; manual review required.")); continue
        seen.add(broker_id)
        candidates = by_id.get(broker_id, [])
        if not candidates:
            output.append(ReconciliationResult(None, broker_id, "UNMATCHED_BROKER_RECORD", False, False, None, False,
                "No local order has this exact broker order ID.")); continue
        if len(candidates) != 1:
            output.append(ReconciliationResult(None, broker_id, "AMBIGUOUS_LOCAL_ID", False, False, None, False,
                "Multiple local orders share this broker ID.")); continue
        local = candidates[0]
        if local.order_id in matched:
            output.append(ReconciliationResult(local.order_id, broker_id, "DUPLICATE_LOCAL_MATCH", False, False, None, False,
                "Local order already matched another broker record.")); continue
        matched.add(local.order_id)
        if not record.instrument or record.instrument != local.instrument:
            output.append(ReconciliationResult(local.order_id, broker_id, "INSTRUMENT_MISMATCH", True, False, None, False,
                "Broker ID matched but instrument differs.")); continue
        expected = local.submitted_expiry_seconds or local.requested_expiry_seconds
        actual = record.broker_confirmed_expiry_seconds
        expiry_ok = actual == expected if actual is not None else None
        if expiry_ok is False: status, reason = "EXPIRY_MISMATCH", "Broker expiry differs from submitted expiry."
        elif expiry_ok is True: status, reason = "IDENTITY_INSTRUMENT_EXPIRY_MATCHED", "Identity, instrument and mapped expiry match; semantic verification remains external."
        else: status, reason = "IDENTITY_MATCHED_EXPIRY_PENDING", "Identity and instrument match; expiry evidence is incomplete."
        output.append(ReconciliationResult(local.order_id, broker_id, status, True, True, expiry_ok, False, reason))
    for local in locals_list:
        if local.broker_order_id and local.order_id not in matched:
            output.append(ReconciliationResult(local.order_id, local.broker_order_id, "LOCAL_ORDER_NOT_IN_HISTORY",
                False, False, None, False, "Not found in this history page; it may be outside the requested page."))
    return output
