# Base AI Hybrid Module (PRACTICE milestone)

Provider-neutral boundary around independent IQ Option libraries: `iqair==1.0.0`
and `iq-core==1.0.11`.

## Safety and isolation

- PRACTICE only; no REAL account mode or REAL execution path exists in this contract.
- One active provider/session at a time. No client, WebSocket, token, profile, or
  mutable response state is shared between adapters.
- Each adapter owns its upstream services and normalizes provider entities at the edge.
- A failed login or PRACTICE verification triggers best-effort cleanup.
- No upstream API package source is copied into this repository.
- Capability declarations and source inspection are not proof of live compatibility.

## Five-package assessment

| Package | Source evidence | Decision |
|---|---|---|
| iqair 1.0.0 | IQ Option Python client, account mode, balance, asset metadata, candles, trades and position state | Primary candidate; existing backend wrapper retained |
| iq-core 1.0.11 | Async IQ Option auth/account, InstrumentService, CandleService, binary/digital/blitz/forex services | Secondary candidate; PRACTICE verification and read-only market data adapter implemented |
| ejtraderiq-js | JavaScript IQ Option wrapper with account selection, candles and trade methods | Separate Node.js process only; not imported into Python |
| iqoptionapi | Older synchronous/threaded IQ Option client with polling and broad exception handling | Legacy reference/fallback only; needs protocol and concurrency validation |
| BinaryOptionsTools-v2 | Supplied README marks IQ Option as roadmap; primary support is PocketOption | Excluded from IQ Option adapters |

## iq-core adapter

- Authenticates through `AuthService.login()`.
- Explicitly selects `AccountType.PRACTICE` and verifies active account type and balance.
- Instantiates `CandleService(websocket)` and `InstrumentService(websocket)`; these are not Profile-owned services.
- `get_assets()` fetches the instrument catalogue and returns normalized `Asset` objects.
- `get_candles()` maps supported timeframe labels to seconds and returns normalized `Candle` objects.
- Candle limit is bounded to 1..1000; unsupported timeframe labels fail closed.
- iq-core constructs candle datetimes with `datetime.fromtimestamp()`, yielding naive host-local datetimes. Adapter therefore accepts an explicit `naive_candle_timezone` (defaults to UTC for UTC-hosted backend deployments). Configure it to the actual host timezone if the process is not UTC.

## Remaining limitations

- CandleService in iq-core catches exceptions and returns an empty list in several failure cases. Empty data therefore cannot always distinguish “no candles” from upstream failure; do not interpret it as a successful market-data response without telemetry.
- The iq-core adapter currently exposes read-only assets, candles and balance. No order submission or settlement methods are wired into UnifiedBroker.
- No live broker test or GitHub Actions result is claimed by this change.
- Order state reconciliation must preserve the difference between not-found, transport failure, and unknown status before any retry logic is enabled.

## Next gates

1. Add adapter-level tests with mocked AuthService, CandleService and InstrumentService.
2. Preserve upstream candle errors distinctly from empty results where the library permits.
3. Normalize payout metadata and validate instrument tradability.
4. Implement idempotent order submission and reconciliation only after read-only tests pass.
5. Run unit tests and Practice read-only integration tests before enabling any Practice order route.
