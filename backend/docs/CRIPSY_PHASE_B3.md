# Cripsy Practice Market Data — Phase B3

## Scope

This phase exposes read-only market metadata from the pinned `cripsy-binary-api==0.3.1` Python binding. It does not enable order execution.

The implementation uses only methods verified in the v0.3.1 Python binding source:

- `Client.assets()`
- `Client.asset_status(symbol)`
- `Client.payout(symbol, seconds)`
- `Client.ticks(symbol, seconds)`

## Authenticated endpoints

| Endpoint | Purpose |
|---|---|
| `GET /api/v1/market/assets` | Broker's native asset catalog |
| `GET /api/v1/market/assets/{instrument}/status` | Native market status |
| `GET /api/v1/market/payout?instrument=EURUSD-OTC&expiration_seconds=60` | Catalog payout for exact symbol and expiry |
| `GET /api/v1/market/ticks?instrument=EURUSD-OTC&seconds=2` | Collect native ticks for 0.1–5 seconds |

All endpoints require the configured Bearer token and reject non-Cripsy connectors. A disconnected Practice session returns HTTP 503. The catalog returns native symbols as-is (for example `EURUSD-OTC`); clients must not rewrite them into display labels such as `EUR/USD` before broker requests.

## Data semantics

- Asset status is limited to the binding's `Open`, `Closed`, and `Suspended` values.
- Payout is requested for the exact symbol and expiration. It is not inferred from a static percentage.
- Tick timestamps remain native epoch milliseconds; bid/ask remain optional and are never synthesized.
- Empty tick arrays are valid: the stream may have no tick during the requested capture window.
- The API caps tick collection at five seconds to prevent long-lived HTTP requests.
- Expiry options are not inferred from the catalog. The caller must request a specific expiry and treat broker rejection as unavailable.

## Safety and limitations

- Read-only only: no `buy`, `buy_digital`, `buy_blitz`, `sell`, or result polling is exposed.
- No Real account mode; the connector is still initialized with `practice=True`.
- No synthetic symbols, prices, payout, or tick values.
- The native Python binding is synchronous; blocking broker calls run in worker threads.
- These are backend endpoints only. Android catalog selection and live tick UI binding are a subsequent phase.
- No live broker smoke test or APK/device validation has been performed by this change.

## Validation

Offline unit tests use a fake native Client to validate field mapping and input guards. They do not claim live IQ Option connectivity.
