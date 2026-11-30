# Cripsy Practice Market Terminal — Android Phase B4

## Android integration

The Android app consumes the authenticated FastAPI market endpoints. The native Cripsy Rust/PyO3 package remains backend-only; no native broker credentials or Cripsy binary are placed in the APK.

- Retrofit DTOs and methods added for asset catalog, market status, payout and ticks.
- ViewModel stores the native catalog and current selected-asset snapshot in UI state.
- Terminal UI displays up to 60 native catalog entries and allows selection of entries whose broker status is `Open`.
- Refresh requests market status, payout for the selected timeframe expiry, and a one-second tick capture.
- Tick data is a bounded snapshot, not a persistent WebSocket subscription.
- The existing local Room database remains the only app-side persistence; this phase does not add cloud storage or external file storage.

## Source-of-truth rules

- Native broker symbol strings are preserved exactly (e.g. `EURUSD-OTC`).
- No local `SUPPORTED_INSTRUMENTS` payout or price is shown as a broker quote.
- A missing payout is displayed as unavailable; it is not replaced with a hardcoded percentage.
- An empty tick list is displayed as no tick received in the capture window.
- A catalog symbol not matching the currently selected symbol must be explicitly selected before market metadata is requested.

## Execution safety

- Cripsy remains a read-only Practice connector.
- Auto Trade is rejected by the ViewModel for Cripsy sessions.
- The trade pipeline exits before risk analysis/order submission whenever the active backend connector is Cripsy.
- Existing CALL/PUT and investment-mode controls remain disabled by the read-only capability gate.
- No Real account path or order method is enabled.

## Validation status

- Source changes and offline tests are committed in the PR branch.
- GitHub Actions currently targets pull requests whose base is `main` or `master`; this stacked PR targets the Phase B2 branch, so those workflows will not run automatically for this PR.
- No Android build, APK install, or live Practice smoke test has been reported as passed. Those remain required before device testing.
