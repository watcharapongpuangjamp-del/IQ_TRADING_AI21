"""Evidence-backed review gate for proposed broker history field mappings.

The gate verifies that reviewed field paths exist in an observed schema profile
and that each mapped field has explicit semantic/unit provenance. It does not
authenticate the cited broker documentation or infer undocumented semantics.
"""
from __future__ import annotations

from dataclasses import dataclass
from typing import Any, Mapping, Optional

from app.connectors.history_mapping import HistoryFieldMapping


@dataclass(frozen=True)
class FieldEvidence:
    field_path: str
    semantic: str
    unit: str
    source_reference: str
    reviewed_by: str
    approved: bool


@dataclass(frozen=True)
class MappingReviewResult:
    accepted: bool
    issues: tuple[str, ...]
    reviewed_fields: tuple[str, ...]
    mapping: Optional[HistoryFieldMapping]


_FIELD_SEMANTICS = {
    "order_id": ("broker_order_id", "identifier"),
    "instrument": ("instrument", "symbol"),
    "opened_at_ms": ("opened_at", "unix_ms"),
    "expiry_at_ms": ("actual_expiry_at", "unix_ms"),
    "settlement_at_ms": ("settlement_at", "unix_ms"),
    "expiry_seconds": ("expiry_duration", "seconds"),
    "contract_type": ("contract_type", "string"),
}


def review_history_mapping(
    mapping: HistoryFieldMapping,
    evidence: list[FieldEvidence],
    schema_profile: Mapping[str, Any],
) -> MappingReviewResult:
    issues: list[str] = []
    fields = schema_profile.get("fields", [])
    observed_paths = {
        item.get("path")
        for item in fields
        if isinstance(item, Mapping) and isinstance(item.get("path"), str)
    }

    evidence_by_path: dict[str, list[FieldEvidence]] = {}
    for item in evidence:
        evidence_by_path.setdefault(item.field_path, []).append(item)

    reviewed: list[str] = []
    for attribute, (expected_semantic, expected_unit) in _FIELD_SEMANTICS.items():
        path = getattr(mapping, attribute)
        if not path:
            continue
        if path not in observed_paths:
            issues.append(f"{attribute.upper()}_PATH_NOT_IN_PROFILE")
            continue

        matching = evidence_by_path.get(path, [])
        # Fail closed on contradictory or incomplete attestations. A single
        # positive row must not override a second row that assigns another
        # meaning/unit to the same observed broker field.
        contradictory = any(
            item.semantic != expected_semantic or item.unit != expected_unit
            for item in matching
        )
        if contradictory:
            issues.append(f"{attribute.upper()}_EVIDENCE_CONFLICT")
            continue
        valid = bool(matching) and all(
            item.approved
            and isinstance(item.source_reference, str)
            and bool(item.source_reference.strip())
            and isinstance(item.reviewed_by, str)
            and bool(item.reviewed_by.strip())
            for item in matching
        )
        if not valid:
            issues.append(f"{attribute.upper()}_EVIDENCE_NOT_APPROVED")
        else:
            reviewed.append(path)

    for required in ("order_id", "instrument"):
        if not getattr(mapping, required):
            issues.append(f"{required.upper()}_MAPPING_REQUIRED")

    accepted = not issues and bool(mapping.order_id and mapping.instrument)
    return MappingReviewResult(
        accepted=accepted,
        issues=tuple(issues),
        reviewed_fields=tuple(sorted(set(reviewed))),
        mapping=mapping if accepted else None,
    )
