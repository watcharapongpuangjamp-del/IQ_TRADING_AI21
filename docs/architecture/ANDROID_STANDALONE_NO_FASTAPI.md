# Android Standalone Migration — Remove FastAPI

Status: migration plan; implementation is staged and must pass acceptance tests before backend deletion.
Target branch: feature/android-native-no-fastapi
Base: feature/standalone-broker-accounting-capital-lock

## 1. Target architecture

The Android APK is the only application runtime and local system of record.

- Jetpack Compose: UI and navigation.
- Kotlin domain layer: strategy selection, technical indicators, signal generation, risk policy, order lifecycle, reconciliation, performance analytics, backtest/replay, readiness assessment and capital epochs.
- Room/SQLite: all local settings, market history, model metadata, trade intents, broker order IDs, settlement evidence, accounting ledger, audit events and assessment records.
- Android Keystore: optional encrypted credential vault. Credentials must never enter Room, logs, crash reports or analytics.
- Android foreground service: explicitly user-started background execution with persistent notification and lifecycle-safe stop/recovery.
- Direct broker connector: isolated Android service using documented/proven network protocol only. Internet remains necessary for IQ Option; no app-owned server is required.

There is no FastAPI process, Replit runtime, remote application database, internal REST API or internal backend WebSocket in the final architecture.

## 2. Dependencies to remove

Remove after all call sites have been migrated and tests pass:

- BackendConnectorClient.kt and FastApiTradingApi interface.
- BackendApiDtos.kt and backend-only DTO/domain conversion paths.
- Retrofit and Retrofit Moshi converter dependencies.
- FastAPI base URL, WebSocket URL, bearer token and backend health/configuration settings.
- Backend connection screens, health indicators and backend retry/reconnect logic.
- Python backend runtime, backend/requirements.txt, backend/app/**, backend-only environment variables and backend deployment instructions.
- Backend-only GitHub Actions workflow and Python backend CI job.

Do not remove OkHttp or Moshi merely because Retrofit is removed: a proven direct broker connector may still need HTTP/WebSocket transport and JSON parsing. Keep only dependencies that have active Android-native call sites.

## 3. Mandatory migration mapping

| Existing backend responsibility | Android-native destination |
|---|---|
| FastAPI state/config endpoints | TradingSessionRepository backed by Room and in-memory session state |
| Candle history and market intelligence | MarketDataRepository + MarketAnalysisEngine |
| Technical indicators and MTF analysis | Kotlin quantitative engine |
| Strategy selection and signals | Kotlin strategy/signal domain services |
| Risk guard and emergency stop | Kotlin RiskManager, enforced inside execution boundary |
| Order pipeline and lifecycle | Kotlin OrderExecutionCoordinator + append-only Room events |
| Broker reconciliation and settlement | BrokerReconciliationService + durable broker identifiers |
| Backtest/replay | Local deterministic engines over Room candle data |
| ML model training/inference/registry | On-device implementation only after model/runtime feasibility and parity tests |
| Performance/readiness/capital epochs | Local accounting and assessment services |

No feature is considered migrated merely because its UI has been recreated. The underlying domain behavior and persistence must be local and tested.

## 4. Broker connector boundary

The Python package iqair==1.0.0 is not a Kotlin library and cannot be imported by the Android app as-is. Do not invent IQ Option endpoints or assume the package's private protocol is stable.

Before enabling direct broker operation, create a connector proof-of-concept that verifies, using controlled PRACTICE tests:

1. Authentication and explicit PRACTICE account verification.
2. Broker account identity, currency and balance.
3. Asset catalog, market-open status and payout quote provenance.
4. Candle/history retrieval and real-time market stream.
5. Turbo/Binary CALL/PUT order submission and broker acknowledgement identifiers.
6. Order status, settlement result and broker-confirmed monetary P&L.
7. Reconciliation after timeout, disconnect, app process death and reconnect.
8. Rate limits, clock/time-zone handling, protocol errors and version changes.

Until every required capability is proven, the connector reports that capability as unavailable and order execution fails closed. No fallback to simulation may be presented as a broker trade.

## 5. Execution and safety invariants

- PRACTICE is the only broker account mode currently permitted.
- REAL remains hard-locked in UI, domain policy and broker adapter; live_authorized remains false.
- SIMULATION and PRACTICE balances, orders and performance ledgers remain isolated.
- Login never submits an order.
- Every order is risk-checked locally immediately before submission.
- Persist intent and idempotency key before network submission.
- A timeout or uncertain acknowledgement becomes UNKNOWN; never blindly resubmit.
- Persist broker identifiers and reconcile before allowing another order where policy requires it.
- Stop Auto Trade on emergency stop, stale market data, unresolved critical order state, reconciliation conflict, capital-preservation stop or service loss.
- Local database is the system of record; no cloud sync or remote app database.
- Credentials are memory-only for the active session unless the user explicitly enables Keystore-backed local remember.

## 6. Migration phases

### Phase A — Inventory and contract freeze
Map every Android call site of BackendConnectorClient, FastApiTradingApi, DTOs, backend settings and backend WebSockets. Record behavior and expected data contracts before replacing anything.

### Phase B — Local domain services
Move or reimplement pure domain engines in Kotlin. Add deterministic unit tests and parity fixtures from the existing Python tests. No broker orders in this phase.

### Phase C — Room persistence
Add versioned Room entities/DAOs/migrations for candles, strategy state, model metadata, orders, lifecycle events, settlements, ledger, reconciliation, capital epochs and audit. Verify restart recovery.

### Phase D — Native broker proof
Implement a narrow PRACTICE-only connector behind an interface. Prove each broker capability listed above. Do not expose unsupported asset types or settlement claims.

### Phase E — Replace UI data flows
Switch ViewModels and screens to local repositories and native services. Remove backend URL/token configuration and all internal FastAPI REST/WebSocket calls. Keep user-visible diagnostics meaningful and local.

### Phase F — Remove FastAPI and Python backend
Only after static search confirms zero runtime references and feature parity tests pass: remove backend source/runtime, Retrofit, backend CI and deployment docs. Preserve useful Python test fixtures or research notes only if converted to platform-neutral test data/docs; do not ship a Python runtime.

### Phase G — APK verification
Run unit tests, Room migration tests, instrumentation tests, offline/local-only tests, PRACTICE connector contract tests, process-death recovery tests and APK build. Inspect the APK dependency tree and source for FastAPI/backend URL/token strings. Confirm REAL remains locked.

## 7. Acceptance criteria

- App installs and launches without Replit, FastAPI, Python runtime, backend URL or bearer token.
- All application settings, trade records, accounting and history survive app restart using local Room/SQLite.
- All non-broker analysis and risk decisions run on-device.
- No internal application REST or WebSocket endpoint exists.
- Direct IQ Option traffic is the only broker network traffic and is independently verified.
- Disconnecting the internet disables broker actions safely while local history, backtest and analysis remain usable.
- Broker timeout/reconnect never duplicates an order.
- Practice account mode is verified before enabling broker order controls.
- REAL order attempts are rejected in all UI and domain paths.
- APK builds and the complete required test suite passes.

## 8. Explicit non-goals

- Do not embed FastAPI/Uvicorn inside the APK.
- Do not keep Replit as a hidden runtime dependency.
- Do not delete the backend before equivalent Android-native behavior and tests exist.
- Do not claim that a successful APK build proves IQ Option login or order execution.
- Do not enable REAL trading as part of this migration.
