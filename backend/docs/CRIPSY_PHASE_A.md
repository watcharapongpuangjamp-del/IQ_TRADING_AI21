# Cripsy Native Adapter — Phase A

This branch introduces the pinned Cripsy 0.3.1 native dependency and a **read-only Practice adapter**.

## Scope

- Adds `app/connectors/cripsy_native.py`.
- Uses the official Python binding: `Client.connect_iqoption(email, password, practice=True)`.
- Verifies both `session().account_type` and `balance().account_type` equal `Practice`; unknown, Real, missing, or malformed values fail closed.
- Reads the Broker balance and native candles; maps Cripsy's candle epoch seconds to the backend's millisecond timestamp convention.
- Uses timeout shielding for the blocking native login and schedules late Client cleanup if login exceeds the configured timeout.
- Does not fabricate bid/ask from candle close; `get_market_data()` remains unavailable until a documented quote contract is integrated.
- Does not synthesize balance, candles, order IDs, or settlement outcomes.
- Does not advertise DEMO order capability. Order submission and reconciliation are deliberately disabled in Phase A.
- Adds isolated adapter tests with a fake binding; no broker credentials or network calls are required.

## Explicitly not done

- The adapter is not selected by `main.py` yet.
- No live IQ Option login or Practice account smoke test has been run.
- No Practice order has been submitted.
- No Android APK changes.
- No change to the existing IQ Option connector, Risk Engine, or execution pipeline.
- REAL remains unauthorized.

## Validation required before Phase B

1. Run backend unit tests and dependency installation on the actual Replit/Linux runtime.
2. Verify the installed wheel imports successfully on the target Python runtime.
3. Run a read-only smoke test using the owner's Practice credentials, confirm returned account type, balance ID, currency, and balance.
4. Compare Cripsy candles with the existing connector over identical symbols/timeframes and validate timestamps/OHLC.
5. Only then consider wiring a selectable `cripsy_native` adapter into FastAPI.

## Platform / supply-chain notes

PyPI 0.3.1 publishes manylinux x86-64 and ARM64 wheels, plus Windows and macOS wheels; it does not publish an Android wheel. PyPI currently reports no provenance metadata for this release. The dependency is therefore pinned exactly and should be reviewed before deployment.
