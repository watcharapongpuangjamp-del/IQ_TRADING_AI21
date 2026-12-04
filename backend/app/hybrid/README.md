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

## iq-core read-only adapter

- Authenticates through `AuthService.login()`, explicitly selects `AccountType.PRACTICE`,
  and verifies active account type and finite balance.
- Instantiates `CandleService(websocket)` and `InstrumentService(websocket)`.
- `get_assets()` returns normalized `Asset` values.
- `get_candles()` maps supported timeframe labels to seconds and returns normalized
  `Candle` values. Limit is bounded to 1..1000.
- Candle timestamps from iq-core may be naive host-local datetimes. The adapter
  accepts an explicit `naive_candle_timezone`; default UTC is appropriate only when
  the backend host is configured to UTC.
- The adapter exposes read-only assets, candles and balance. It has no order methods.

## Market-data health monitor

`MarketDataHealthMonitor` classifies observations as:
`CONNECTION_LOST`, `API_ERROR`, `NO_DATA`, `STALE_DATA`, or `DATA_AVAILABLE`.
It rejects naive and future candle timestamps. It does not fabricate or repair data.
The default stale threshold is 120 seconds and is configurable.

Important: the upstream iq-core CandleService can catch exceptions and return an
empty list. In that case the monitor can only report `NO_DATA` unless the adapter
also receives an explicit error signal. An empty list is not proof that the market
is closed or that the API call succeeded.

## Five-package assessment

| Package | Source evidence | Decision |
|---|---|---|
| iqair 1.0.0 | IQ Option Python client, account mode, balance, asset metadata, candles, trades and position state | Primary candidate; existing backend wrapper retained |
| iq-core 1.0.11 | Async IQ Option auth/account, InstrumentService, CandleService, binary/digital/blitz/forex services | Secondary candidate; PRACTICE verification and read-only market data adapter implemented |
| ejtraderiq-js | JavaScript IQ Option wrapper with account selection, candles and trade methods | Separate Node.js process only |
| iqoptionapi | Older synchronous/threaded IQ Option client with polling and broad exception handling | Legacy reference/fallback only |
| BinaryOptionsTools-v2 | Supplied README marks IQ Option as roadmap; primary support is PocketOption | Excluded from IQ Option adapters |

## Validation status

Adapter and health-monitor tests are mocked tests. They do not authenticate to IQ Option,
prove current broker protocol compatibility, or place Practice orders. No live execution
or settlement test is claimed. GitHub Actions must run these tests before the milestone
is considered verified.

## Next gates

1. Run backend unit tests in the repository's supported environment.
2. Add explicit telemetry for CandleService empty-result ambiguity.
3. Normalize payout metadata and validate instrument tradability.
4. Implement idempotent order submission and reconciliation only after read-only tests pass.
