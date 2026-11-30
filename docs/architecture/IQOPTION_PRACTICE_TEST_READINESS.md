# IQ Option PRACTICE Test Readiness

## Objective

Prepare two independent test lanes:

1. **Local Model Test** — works without an IQ Option login, FastAPI, cloud database, or backend token. It validates local candles/simulation, technical analysis, signal generation, strategy selection, multi-timeframe analysis, risk policy, and simulated order/P&L accounting in SQLite.
2. **IQ Option PRACTICE Broker Test** — may be marked connected only after a real authenticated broker session is established, the account type is read back as PRACTICE, and the balance plus currency are read from that authenticated session. Order acceptance and settlement must be confirmed from broker-originated identifiers/events.

A user-created PRACTICE account is suitable for isolated broker integration testing; it does not make a locally fabricated connector response a broker response.

## Repository findings (verified)

- `backend/app/connectors/iqoption_broker.py` currently fabricates connection success by setting `_connected = True`.
- Its market prices and candles are generated with random values.
- Its balance is initialized from a local constructor argument.
- Its order submission generates random local order IDs and random WIN/LOSS outcomes, then returns `SETTLED`.
- This class is therefore a **simulator**, not an IQ Option broker adapter. It must never be used to verify PRACTICE login, balance, order acceptance, or settlement.
- Android `TradingViewModel.connectPracticeAccount` is deliberately fail-closed until a verified native connector exists.
- Android local model engines and SIMULATION mode are available for model tests. Their results must remain labelled SIMULATION.

## Protocol integration constraints

IQ Option does not provide a public, officially supported developer trading API in the sources reviewed. Community libraries implement an unofficial protocol over HTTPS and WebSocket; this protocol may change and is not broker-supported. Treat any such adapter as experimental and isolate it behind a replaceable interface.

The community `iqoptionapi` documentation describes account operations such as selecting PRACTICE, reading balance/currency, and resetting a practice balance. These are useful protocol references, not an official contract or guarantee of current compatibility.

Reference material:
- https://github.com/iqoptionapi/iqoptionapi
- https://iqoptionapi.github.io/iqoptionapi/en/account/account/
- https://github.com/victalejo/iqoptionapi

## Required Native connector contract

Implement behind a Kotlin interface with these operations:

- `connect(credentials)` — authenticate and report explicit MFA/challenge requirements; never bypass MFA.
- `selectPracticeAccount()` — explicitly select PRACTICE; reject REAL and unknown account modes.
- `getAuthenticatedProfile()` — read account identity metadata without logging secrets/session tokens.
- `getBalance()` — return amount and broker-reported currency from the authenticated session.
- `getInstrumentCatalog()` — return broker instrument IDs and availability; do not assume display symbols are executable IDs.
- `getCandles(instrumentId, timeframe, count)` and streaming market updates — include source, server timestamp, and freshness.
- `submitOrder(order, idempotencyKey)` — persist local order intent before network submission; return broker order ID only when the broker confirms acceptance.
- `getOrderStatus(brokerOrderId)` / `reconcile()` — resolve pending orders and broker settlement evidence.
- `disconnect()` — close streams and clear in-memory session state.

## Hard safety gates

- No PRACTICE success state without authenticated session + verified account type + broker balance/currency.
- No order submission when account mode is not exactly PRACTICE.
- REAL must be rejected at UI, domain, repository, and connector layers.
- Do not store passwords in SQLite, logs, analytics, crash reports, or source control. Prefer Android Keystore-backed encryption for credentials only when the user explicitly enables it; keep session cookies/tokens memory-only unless a reviewed secure persistence design is approved.
- Never disable TLS certificate validation.
- Do not silently bypass MFA, CAPTCHA, device confirmation, or broker security challenges.
- Persist an order intent and stable idempotency key before submission.
- A timeout or ambiguous response becomes UNKNOWN and blocks further automatic submissions until reconciliation.
- Never synthesize broker order IDs, account balances, WIN/LOSS results, or settlement evidence.
- Market data must be marked STALE/UNAVAILABLE when the stream is disconnected or timestamps exceed the freshness threshold.
- SIMULATION and PRACTICE ledgers must be separate.

## Acceptance test sequence

1. Build/install APK with no backend URL/token configured.
2. Run Local Model Test offline; confirm signal/strategy/risk results are stored locally and labelled SIMULATION.
3. Confirm Practice login is unavailable rather than falsely successful until the native adapter passes verification.
4. Connect to the user's PRACTICE account only; verify account mode, broker balance, and currency.
5. Disconnect/reconnect; verify session recovery and credential redaction.
6. Fetch broker candles and verify timestamps, instrument IDs, and data freshness.
7. Submit one manually initiated minimum-size PRACTICE order only after risk checks and durable local intent.
8. Simulate a network timeout in tests; assert UNKNOWN state, no blind retry, and reconciliation gate.
9. Confirm broker-originated order ID, final settlement, and account balance delta before recording a settled PRACTICE trade.
10. Run Auto Trade in PRACTICE only after all preceding checks pass.

## Current release status

- Local Model Test: available through SIMULATION engines; continue validating on-device.
- PRACTICE broker integration: NOT READY / NOT VERIFIED.
- REAL trading: LOCKED.
- FastAPI removal: in progress; do not claim standalone until all runtime call sites are migrated and verified.
