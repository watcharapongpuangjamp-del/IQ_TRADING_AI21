"""Conservative validation for normalized broker history records.

This module checks internal consistency only. It does not establish broker field
semantics, prove expiry, or authorize model learning.
"""
from __future__ import annotations

from dataclasses import dataclass
from typing import Iterable

from app.connectors.history_mapping import NormalizedHistoryRecord


@dataclass(frozen=True)
class HistoryValidationResult:
    valid: bool
    identity_complete: bool
    instrument_complete: bool
    timestamps_consistent: bool
    expiry_evidence_present: bool
    learning_eligible: bool
    issues: tuple[str, ...]


def validate_history_record(record: NormalizedHistoryRecord) -> HistoryValidationResult:
    issues: list[str] = []

    identity_ok = bool(record.broker_order_id and record.broker_order_id.strip())
    instrument_ok = bool(record.instrument and record.instrument.strip())

    if not record.mapping_applied:
        issues.append("FIELD_MAPPING_NOT_APPLIED")
    if not identity_ok:
        issues.append("BROKER_ORDER_ID_MISSING")
    if not instrument_ok:
        issues.append("INSTRUMENT_MISSING")

    opened = record.opened_at_ms
    expiry = record.actual_expiry_timestamp_ms
    settled = record.settlement_timestamp_ms
    timestamps_ok = True

    for name, value in (
        ("OPEN_TIME", opened),
        ("EXPIRY_TIME", expiry),
        ("SETTLEMENT_TIME", settled),
        ("EXPIRY_DURATION", record.broker_confirmed_expiry_seconds),
    ):
        if value is not None and (isinstance(value, bool) or not isinstance(value, int) or value <= 0):
            timestamps_ok = False
            issues.append(f"{name}_NOT_POSITIVE_INTEGER")

    if opened is not None and expiry is not None and expiry <= opened:
        timestamps_ok = False
        issues.append("EXPIRY_NOT_AFTER_OPEN")

    if expiry is not None and settled is not None and settled < expiry:
        timestamps_ok = False
        issues.append("SETTLEMENT_BEFORE_EXPIRY")

    if opened is not None and expiry is not None and record.broker_confirmed_expiry_seconds is not None:
        delta_ms = expiry - opened
        if delta_ms % 1000 != 0 or delta_ms // 1000 != record.broker_confirmed_expiry_seconds:
            timestamps_ok = False
            issues.append("EXPIRY_DURATION_CONFLICTS_WITH_TIMESTAMPS")

    expiry_present = bool(
        record.broker_confirmed_expiry_seconds is not None
        and (expiry is not None or (opened is not None and record.broker_confirmed_expiry_seconds > 0))
    )

    if not expiry_present:
        issues.append("EXPIRY_EVIDENCE_INCOMPLETE")

    # Deliberately never true: this validator has no independent broker
    # documentation/provenance channel and cannot verify field semantics.
    return HistoryValidationResult(
        valid=not issues,
        identity_complete=identity_ok,
        instrument_complete=instrument_ok,
        timestamps_consistent=timestamps_ok,
        expiry_evidence_present=expiry_present,
        learning_eligible=False,
        issues=tuple(issues),
    )


def validate_history_records(
    records: Iterable[NormalizedHistoryRecord],
) -> list[HistoryValidationResult]:
    return [validate_history_record(record) for record in records]
