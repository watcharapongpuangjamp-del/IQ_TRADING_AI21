from __future__ import annotations
from collections import Counter
from typing import Any, Dict, Iterable, List

IDENTIFIER_HINTS = ("order", "position", "deal", "id", "ticket")
OPEN_TIME_HINTS = ("open", "created", "start", "purchase", "entry")
EXPIRY_TIME_HINTS = ("expiry", "expire", "expiration", "end", "close")
SETTLEMENT_HINTS = ("settle", "result", "closed", "pnl", "profit")

def _type_name(value: Any) -> str:
    if value is None: return "null"
    if isinstance(value, bool): return "boolean"
    if isinstance(value, dict): return "object"
    if isinstance(value, list): return "array"
    if isinstance(value, (int, float)): return "number"
    if isinstance(value, str): return "string"
    return type(value).__name__

def _walk(value: Any, prefix: str = "") -> Iterable[tuple[str, Any]]:
    if isinstance(value, dict):
        for key, child in value.items():
            path = f"{prefix}.{key}" if prefix else str(key)
            yield path, child
            yield from _walk(child, path)
    elif isinstance(value, list):
        for child in value[:3]:
            yield from _walk(child, f"{prefix}[]")

def profile_history_payload(raw: Any) -> Dict[str, Any]:
    """Describe payload structure without exposing values or asserting semantics."""
    if isinstance(raw, dict):
        records = raw.get("records", raw.get("history", raw.get("data", raw)))
    else: records = raw
    if isinstance(records, dict): rows: List[Any] = [records]
    elif isinstance(records, list): rows = records
    else: rows = []
    field_types: Dict[str, Counter[str]] = {}
    for row in rows[:100]:
        if not isinstance(row, (dict, list)): continue
        for path, value in _walk(row):
            field_types.setdefault(path, Counter())[_type_name(value)] += 1
    fields = [{"path": path, "types": dict(sorted(types.items())),
               "observed_in_records": sum(types.values())}
              for path, types in sorted(field_types.items())]
    def candidates(hints: tuple[str, ...]) -> List[str]:
        return [field["path"] for field in fields
                if any(hint in field["path"].lower() for hint in hints)]
    return {
        "record_count": len(rows), "profiled_record_count": min(len(rows), 100),
        "fields": fields,
        "candidate_identifier_fields": candidates(IDENTIFIER_HINTS),
        "candidate_open_time_fields": candidates(OPEN_TIME_HINTS),
        "candidate_expiry_fields": candidates(EXPIRY_TIME_HINTS),
        "candidate_settlement_fields": candidates(SETTLEMENT_HINTS),
        "schema_verified": False, "expiry_confirmation_available": False,
        "notice": "Field names are heuristic candidates only; inspect broker documentation and values before mapping.",
    }
