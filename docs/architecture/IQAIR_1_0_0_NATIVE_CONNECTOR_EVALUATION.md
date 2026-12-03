# iqair 1.0.0 Evaluation for IQ Option PRACTICE Connector

## Decision

Use the supplied `iqair-1.0.0` source distribution as a protocol and behavior reference for the native Android connector. Do not package or execute its Python runtime in the standalone APK.

The package identifies itself as an unofficial IQ Option WebSocket trading wrapper. Its README states that its examples and live-backend tests target PRACTICE, and documents login, balance selection, candles, streaming, position updates, and trade submission. These are claims made by the package; they are not independently verified by this repository.

## Source inspection findings

Inspected source files in the supplied archive:

- `iqair/api.py`
- `iqair/client.py`
- `iqair/streaming.py`
- `iqair/ws/client.py`
- `iqair/broker.py`
- `README.md`
- `pyproject.toml`

Relevant API behavior:

| Capability | Source entry point | Native connector requirement |
|---|---|---|
| Login/session | `IQOptionClient.connect()` | Establish authenticated session; handle challenge and expiry without logging credentials |
| Account mode | `change_balance("PRACTICE")`, `get_balance_mode()` | Select PRACTICE and independently read back account type; reject REAL |
| Balance | `get_balance()`, `get_balances()` | Read broker-originated amount and currency; never synthesize values |
| Instruments | `get_asset_metadata()` and instrument methods | Preserve broker instrument IDs and tradability |
| Historical candles | `get_candles()` | Validate timestamp, OHLC consistency, timeframe and source |
| Streaming | `api.stream.candles()`, `api.stream.price()` | Reconnect with bounded backoff; deduplicate and order events |
| Turbo/binary order | `buy()`, `sell_option()` | Persist local intent before submit; reconcile ambiguous responses |
| Position/settlement | position and trade update methods | Use broker-originated order IDs and settlement evidence |

## Critical security blocker

The supplied source has an insecure TLS configuration in `iqair/api.py`, in `start_websocket()`:

```python
{"check_hostname": False, "cert_reqs": ssl.CERT_NONE, "ca_certs": "cacert.pem"}
```

This disables hostname and certificate verification. It must not be copied into the Android implementation. The native connector must use platform TLS certificate and hostname validation, with no trust-all manager, no permissive verifier, and no certificate-validation bypass.

The source also contains blocking wait loops in several API methods. The Kotlin implementation must use coroutine-based timeouts, cancellation, bounded reconnects, and explicit connection states rather than reproducing unbounded busy-waits.

## Native implementation plan

1. **Read-only authentication/session milestone**
   - PRACTICE-only account selection.
   - Session read-back must prove account mode is PRACTICE.
   - Read account ID, balance and currency from broker responses.
   - Handle OTP/challenge as a separate state.
   - No credential persistence by default; never log passwords, cookies, SSID or tokens.

2. **Read-only market-data milestone**
   - Fetch instruments and historical candles.
   - Add streaming only after historical data passes schema and timestamp checks.
   - Reject malformed, stale, duplicated or out-of-order data.
   - Feed verified candles into existing local technical-analysis and signal engines.

3. **PRACTICE execution milestone**
   - Keep execution disabled until read-only acceptance tests pass.
   - Use `LocalOrderExecutionCoordinator` and the Room ledger.
   - Persist order intent and idempotency key before network submission.
   - Treat timeout/ambiguous acknowledgement as UNKNOWN; reconcile before any further submission.
   - Confirm broker order ID, status and settlement from broker-originated evidence.

4. **Standalone APK boundary**
   - Implement the adapter in Kotlin; do not add Python, FastAPI, Replit server, or remote backend dependencies.
   - Keep all model, risk, order-ledger and history processing local in the app.
   - PRACTICE is the only representable broker account mode. REAL must remain unavailable at the type and UI boundaries.

## Acceptance criteria

- A successful login alone is not sufficient to show Connected.
- The app must read back and verify PRACTICE mode from the authenticated session.
- The displayed balance and currency must match the broker response.
- At least one instrument and a sequence of valid broker candles must be received and validated.
- The local model must produce a signal from those received candles, with the input candle range recorded.
- Before enabling PRACTICE order submission, tests must cover rejected orders, delayed acknowledgements, duplicate requests, disconnects, reconnects, UNKNOWN reconciliation, and broker-confirmed settlement.
- No test may use REAL mode or claim a simulated result as broker evidence.

## Current status

The repository currently contains the `PracticeBrokerGateway` interface and an unavailable fail-closed implementation. It does not yet contain a verified native IQ Option protocol adapter. The Python package is a reference source, not a drop-in Android connector. No successful broker login or live PRACTICE order has been established by this document.
