# C1 Snapshot Review

## Review result
- Supplied snapshot contains useful Cripsy Practice execution and reconciliation safeguards.
- Backend pytest: 77 passed in local review.
- Pure-Python engine unittest: 25 passed in local review.
- Android Gradle tests/build and live IQ Option Practice smoke test were not run.

## Required corrections before importing the snapshot
- Replace stale JUnit assertThrows usage in TradingEnginesUnitTest.kt with runCatching and an explicit IllegalArgumentException assertion.
- Add feature/cripsy-c1-fixed-snapshot to both Android and backend GitHub Actions branch filters.
- Exclude public/assets/aistudio/google-services_03d9de6f.json from the import package; use the GOOGLE_SERVICES_JSON repository secret if Firebase config is needed.

## Useful C1 behavior
- Treat buy() transport/binding failures as ambiguous rather than definitive FAILED.
- Settle broker Equal outcomes as DRAW with zero PnL.
- Read payout from the broker before order submission; fail closed if unavailable.
- Allow operator-confirmed manual resolution only for UNKNOWN orders without a broker order ID.
- Do not fabricate exit prices when the API does not provide a verified close price.

## Verification boundary
These tests validate local code paths and mocked broker behavior. They do not prove successful order placement or settlement on an IQ Option Practice account. Keep unsupported Binary expiry durations fail-closed and LIVE trading disabled.
