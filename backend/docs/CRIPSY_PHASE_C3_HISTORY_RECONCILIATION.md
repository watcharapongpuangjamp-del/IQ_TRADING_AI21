# Cripsy Practice History Reconciliation (C3.1-C3.4)

## Read-only discovery
The connector calls only the documented `Client.history(limit, offset, symbol)` method. The authenticated endpoint is:

`GET /api/v1/market/closed-position-history?limit=50&offset=0`

History payload fields are preserved verbatim. Schema profiling reports JSON field paths, observed types and heuristic candidates, but does not expose field values or declare the broker schema verified.

## Explicit mapping
No default field mapping is enabled. An operator-reviewed `HistoryFieldMapping` is required after inspecting a real Practice payload and broker documentation. Normalization is diagnostic only; completeness is not expiry verification.

## Reconciliation
Matching requires an exact mapped broker order ID and exact instrument. Duplicate and ambiguous IDs, instrument mismatches, expiry mismatches, and missing history records are surfaced. Every result remains `learning_eligible=False`.

## Safety
This feature is read-only. It does not place, cancel, sell or resubmit orders. It does not mark C3.0 expiry as VERIFIED, authorize LIVE, or enable model training. Practice connector guards remain in force.

## API contract tests

The API test suite covers missing Bearer authorization, rejection of non-Cripsy connectors, disconnected Practice sessions, invalid instrument formats, and successful read-only history forwarding with query parameters. These tests use a mocked connector and do not replace a real Practice-session payload validation.

The API contract tests additionally cover out-of-range pagination (422) and sanitized upstream failures (502); the latter asserts that private upstream exception text is not returned to the client.

## C3.6 structural history validation

`history_validation.py` checks normalized records for required identity/instrument fields, positive integer time/duration values, expiry-after-open ordering, settlement-not-before-expiry ordering, and consistency between timestamp delta and mapped expiry duration. It is a structural consistency gate only. It does not prove that broker fields have the asserted meanings or units, does not independently verify expiry, and always returns `learning_eligible=False`. Real Practice payload inspection and broker documentation remain required before configuring a production mapping.

## C3.7 evidence-backed mapping review gate

`history_mapping_review.py` accepts a proposed mapping only when every configured field path appears in the observed schema profile and has explicit reviewed evidence metadata: expected semantic, expected unit, non-empty source reference, reviewer, and approval. Order ID and instrument mappings are mandatory. Rejected reviews return issues and no usable mapping.

This is a governance/consistency gate, not cryptographic proof that a cited document is authentic or that the reviewer interpreted it correctly. The broker documentation and real Practice payload must still be inspected by an operator. No mapping is preconfigured, and learning remains disabled.
