# iqair 1.0.0 Source Audit — Security and Native Porting Notes

Source archive: user-supplied `iqair-1.0.0.tar` (POSIX tar archive; package directory `iqair-1.0.0/`).

This document records direct source inspection. It supersedes any earlier summary that described only the WebSocket TLS setting as insecure.

## Package identity and scope

The archive's `README.md` describes `iqair` as an unofficial Python wrapper for IQ Option's WebSocket trading API. `setup.py` declares package version 1.0.0, Python >=3.9, and runtime dependencies `requests>=2.31.0` and `websocket-client>=1.9.0`. FastAPI/Uvicorn are optional extras under the `agent` extra, not core runtime dependencies.

The README states that its examples and tests use PRACTICE and that some endpoints were checked against live backend traffic. These are package-author claims; this archive inspection does not independently verify current server compatibility.

## Confirmed source-level security blockers

### 1. HTTPS certificate verification is disabled

In `iqair/api.py`, `IQOptionAPI.__init__` sets:

```python
self.session.verify = False
```

This disables certificate verification for the Requests HTTPS session.

### 2. WebSocket hostname and certificate verification are disabled

In `iqair/api.py`, `start_websocket()` calls `run_forever` with:

```python
sslopt={
    "check_hostname": False,
    "cert_reqs": ssl.CERT_NONE,
    "ca_certs": "cacert.pem",
}
```

The source also suppresses urllib3 warnings for unverified HTTPS requests. This is not a safe configuration for account authentication or session traffic.

**Porting rule:** do not copy either TLS override. The Android implementation must use standard platform TLS validation and hostname verification. No trust-all certificate manager, permissive hostname verifier, certificate bypass, or insecure fallback is allowed.

## Account-mode verification behavior in source

In `iqair/client.py`:

- `change_balance("PRACTICE")` finds the profile balance whose `type == 4` and sets its balance ID.
- `change_balance("REAL")` finds `type == 1`.
- `get_balance_mode()` reads the selected balance ID from profile balances and returns REAL for type 1 or PRACTICE for type 4.
- `get_balance()` reads the matching balance amount from `get_balances()`.

**Native port requirement:** the app must never expose a REAL selector. After selecting PRACTICE, read the profile again and verify the selected balance ID maps to type 4. If the profile is missing, ambiguous, or maps to another type, fail closed and disconnect. Do not infer PRACTICE merely because a change-balance request was sent or acknowledged.

## Relevant source entry points

| Capability | Source entry point |
|---|---|
| Client connection | `IQOptionClient.connect()` in `iqair/client.py` |
| Account selection | `IQOptionClient.change_balance()` |
| Account-mode readback | `IQOptionClient.get_balance_mode()` |
| Balances | `IQOptionClient.get_balances()`, `get_balance()` |
| Asset metadata | `IQOptionClient.get_asset_metadata()` |
| Historical candles | `IQOptionClient.get_candles()` |
| Turbo/binary order | `IQOptionClient.buy()`, `sell_option()` |
| Streaming facade | `iqair/streaming.py` |
| WebSocket transport | `iqair/ws/client.py` |
| Low-level HTTP and WebSocket setup | `iqair/api.py` |

The package includes more trading modes than the first app milestone needs. Do not port every mode. Initial scope is read-only PRACTICE session, balance, instruments, and candles. Turbo/binary execution is a later, separately gated milestone.

## Reliability and implementation hazards

The Python client contains synchronous polling loops and thread-based connection handling. Examples include waiting for `global_value.balance_id`, waiting for `balances_raw`, and waiting for candle responses. Some loops have no timeout. The Android port must not reproduce these loops.

Required Kotlin behavior:

- coroutine-based request/response correlation;
- finite timeout for every request;
- cancellation propagation;
- bounded reconnect with exponential backoff and jitter;
- explicit states: DISCONNECTED, CONNECTING, AUTHENTICATING, CHALLENGE_REQUIRED, VERIFYING_PRACTICE, CONNECTED_PRACTICE, DEGRADED, DISCONNECTING;
- stale-session invalidation;
- bounded inbound message queues and backpressure;
- strict JSON schema and numeric validation;
- redact credentials, cookies, SSID, tokens and raw authentication payloads from logs.

## Native milestone acceptance tests

### Milestone A — authenticated PRACTICE session (read-only)
1. Login succeeds without disabling TLS verification.
2. Challenge/OTP is surfaced explicitly; do not bypass it.
3. Profile is read after authentication.
4. The selected balance ID is confirmed to have profile type 4.
5. Any REAL type (1), missing profile, unknown type, or mismatch causes disconnect and failure.
6. Balance amount and currency are taken only from broker responses.
7. Credentials and session tokens do not appear in logs or persistent Room records.

### Milestone B — market data (read-only)
1. Instruments are returned by the broker.
2. Candle response instrument, timeframe and timestamps are validated.
3. OHLC values are finite and satisfy high >= max(open, close), low <= min(open, close), high >= low.
4. Duplicate and out-of-order candles are handled deterministically.
5. Stream disconnects mark data stale; the model must not act on stale candles.
6. Broker data source and received-at time are recorded locally.

### Milestone C — PRACTICE order execution
Do not enable until Milestones A and B pass. Use the existing local order ledger and coordinator. Persist intent before network submission. Ambiguous acknowledgements become UNKNOWN and must be reconciled; never blindly retry. Only broker-originated order IDs and settlement evidence may update the ledger.

## Architecture decision

The archive is a Python protocol reference, not a drop-in Android dependency. The app remains Kotlin/Jetpack Compose + Room/SQLite, with no Python runtime, FastAPI server, Replit backend, or cloud database dependency in the final APK.

## Current repository status

The repository has a `PracticeBrokerGateway` boundary and an unavailable fail-closed implementation. It does not yet have a verified native IQ Option transport or a successful PRACTICE login test. This audit does not claim that the app can currently connect to IQ Option.
