"""Explicit operator-reviewed mapping; never independently verifies expiry."""
from __future__ import annotations
from dataclasses import dataclass
from typing import Any, Mapping, Optional

@dataclass(frozen=True)
class HistoryFieldMapping:
    order_id: str
    instrument: str
    opened_at_ms: Optional[str] = None
    expiry_at_ms: Optional[str] = None
    settlement_at_ms: Optional[str] = None
    expiry_seconds: Optional[str] = None
    contract_type: Optional[str] = None

@dataclass(frozen=True)
class NormalizedHistoryRecord:
    broker_order_id: Optional[str]
    instrument: Optional[str]
    opened_at_ms: Optional[int]
    actual_expiry_timestamp_ms: Optional[int]
    settlement_timestamp_ms: Optional[int]
    broker_confirmed_expiry_seconds: Optional[int]
    broker_contract_type: Optional[str]
    mapping_applied: bool
    expiry_evidence_complete: bool
    reason: str

def _get_path(record: Mapping[str, Any], path: Optional[str]) -> Any:
    if not path: return None
    current: Any = record
    for part in path.split("."):
        if not part or not isinstance(current, Mapping) or part not in current: return None
        current = current[part]
    return current

def _positive_int(value: Any) -> Optional[int]:
    if isinstance(value, bool) or value is None: return None
    try: number = float(value)
    except (TypeError, ValueError): return None
    if not number.is_integer() or number <= 0: return None
    return int(number)

def normalize_history_record(record: Mapping[str, Any],
                             mapping: Optional[HistoryFieldMapping] = None) -> NormalizedHistoryRecord:
    if not isinstance(record, Mapping): raise TypeError("History record must be an object.")
    if mapping is None:
        return NormalizedHistoryRecord(None, None, None, None, None, None, None, False, False,
            "No operator-reviewed broker field mapping has been configured.")
    order_raw = _get_path(record, mapping.order_id)
    symbol_raw = _get_path(record, mapping.instrument)
    order_id = str(order_raw).strip() if order_raw is not None else None
    instrument = str(symbol_raw).strip() if symbol_raw is not None else None
    opened = _positive_int(_get_path(record, mapping.opened_at_ms))
    expiry_at = _positive_int(_get_path(record, mapping.expiry_at_ms))
    settled = _positive_int(_get_path(record, mapping.settlement_at_ms))
    duration = _positive_int(_get_path(record, mapping.expiry_seconds))
    contract_raw = _get_path(record, mapping.contract_type)
    contract = str(contract_raw).strip().upper() if contract_raw is not None else None
    if duration is None and opened is not None and expiry_at is not None and expiry_at > opened:
        delta_ms = expiry_at - opened
        if delta_ms % 1000 == 0: duration = delta_ms // 1000
    identity_ok = bool(order_id and instrument)
    evidence_ok = bool(identity_ok and duration and (expiry_at or (opened and duration)))
    reason = ("Mapped fields extracted; expiry duration and identity evidence are present. Broker semantics still require operator verification."
              if evidence_ok else "Mapped fields are incomplete; do not use this record to confirm expiry.")
    return NormalizedHistoryRecord(order_id, instrument, opened, expiry_at, settled, duration,
                                   contract, True, evidence_ok, reason)
