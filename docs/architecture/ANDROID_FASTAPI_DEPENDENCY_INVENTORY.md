# FastAPI Dependency Inventory — Android Standalone Migration

Status: Phase A inventory checkpoint; no runtime code removed in this commit.
Branch: `feature/android-native-no-fastapi`
Repository: `watcharapongpuangjamp-del/IQ_TRADING_AI21`

## 1. Current Android dependency graph

The current Android runtime is not standalone yet:

```text
AppNavigation
  └─ constructs BackendConnectorClient
       ├─ Retrofit / FastApiTradingApi
       ├─ OkHttp HTTP transport
       └─ OkHttp WebSocket transport
TradingViewModel
  ├─ BackendConnectorClient (REST + market/signal/system WebSockets)
  ├─ SecureCredentialVault (backend URL, WS URL, backend token, integration settings)
  ├─ LocalTradingRepository
  │    └─ Room/SQLite
  └─ local Kotlin engines
       ├─ TechnicalAnalysisEngine
       ├─ SignalEngine
       ├─ RiskManagementEngine
       ├─ LocalStrategySelectorEngine
       ├─ MultiTimeframeLocalEngine
       ├─ LocalBacktestEngine
       ├─ MarketSimulationEngine
       ├─ PerformanceAnalyticsEngine
       └─ LiveReadinessEvaluator
```

Primary source files:
- `app/src/main/java/com/example/ui/AppNavigation.kt` — constructs the backend client and injects it into the ViewModel.
- `app/src/main/java/com/example/viewmodel/TradingViewModel.kt` — orchestrates backend REST, three WebSocket channels, local simulation, risk, order submission, reconciliation, ML, backtest, diagnostics and account connection.
- `app/src/main/java/com/example/data/remote/BackendConnectorClient.kt` — Retrofit interface, REST methods, WebSocket transport and URL resolution.
- `app/src/main/java/com/example/data/remote/BackendApiDtos.kt` — API transport DTOs and conversions into domain models.
- `app/src/main/java/com/example/security/SecureCredentialVault.kt` — persists backend URL/WS URL and tokens/settings using the app's credential/settings storage.
- `app/src/main/java/com/example/data/repository/LocalTradingRepository.kt` — local repository already exists for user profile, strategy, risk policy, trade cache, daily summaries and candle cache.
- `app/src/main/java/com/example/data/local/TradingDatabase.kt` — Room database currently has cached candles, trade logs/cache, user profiles, strategy config, risk policy and daily summaries.

## 2. Retrofit contract inventory

All declarations below are in `BackendConnectorClient.kt` under `FastApiTradingApi`.

| REST route | Current purpose | Android-native replacement |
|---|---|---|
| `GET /api/v1/health` | Backend health, connector capability and mode | Local `AppDiagnostics` plus separate broker connector status |
| `GET /api/v1/candles` | Latest candles | Broker market-data adapter -> Room candle repository |
| `GET /api/v1/candles/history` | Historical candles | Broker/history provider -> Room |
| `GET /api/v1/market/intelligence` | Data quality, MTF and signal package | Kotlin data-quality, MTF and signal engines |
| `POST /api/v1/replay/start` | Start backend replay | Local deterministic replay engine |
| `POST /api/v1/replay/step` | Advance backend replay | Local replay cursor |
| `POST /api/v1/replay/reset` | Reset backend replay | Local replay cursor |
| `GET /api/v1/state` | Backend trading state | Room-backed local session state |
| `POST /api/v1/iqoption/connect` | Connect PRACTICE through Python broker connector | New isolated native broker connector; unavailable until protocol proof |
| `POST /api/v1/iqoption/disconnect` | Disconnect broker session | Native connector session lifecycle |
| `GET /api/v1/assets/catalog` | Broker asset catalog | Native broker capability/catalog adapter |
| `PUT /api/v1/strategy` | Sync strategy config | Local Room strategy repository |
| `PUT /api/v1/risk/policy` | Sync risk policy | Local Room policy repository; enforce at execution boundary |
| `POST /api/v1/risk/emergency-stop` | Remote emergency stop | Local durable stop latch; connector cancel/stop only if verified |
| `POST /api/v1/risk/reset-emergency-stop` | Remote reset | Local reset requiring explicit user action and checks |
| `POST /api/v1/mode` | Switch remote execution mode | Local mode policy; PRACTICE only, REAL hard-locked |
| `POST /api/v1/orders` | Submit order through backend | Native broker connector behind durable order coordinator |
| `GET /api/v1/orders` | List backend orders | Room order repository plus broker reconciliation |
| `GET /api/v1/orders/{orderId}/events` | Fetch lifecycle history | Append-only local order event log |
| `POST /api/v1/trading/reconcile` | Reconcile all orders | Native broker reconciliation service |
| `POST /api/v1/orders/{orderId}/reconcile` | Reconcile one order | Native broker reconciliation service |
| `GET /api/v1/ml/models` | Model registry | Local model registry metadata in Room/files |
| `GET /api/v1/ml/active` | Active model lookup | Local model registry |
| `POST /api/v1/ml/train` | Train model remotely | On-device training only if runtime/performance feasibility is proven; otherwise keep as offline research tool, not runtime dependency |
| `POST /api/v1/ml/models/{modelId}/promote` | Promote model | Local governed model promotion with validation evidence |
| `POST /api/v1/ml/models/{modelId}/drift-check` | Model drift check | Local drift evaluator over persisted features/results |
| `POST /api/v1/ml/models/{modelId}/rollback` | Roll back model | Local versioned registry rollback |
| `GET /api/v1/strategies` | Strategy list/selection report | Local strategy registry and selector |
| `POST /api/v1/strategies/select` | Remote strategy selection | `LocalStrategySelectorEngine` |
| `GET /api/v1/trading/performance` | Performance report | Local accounting/analytics over broker-confirmed settled records |
| `POST /api/v1/backtest/run` | Run backend backtest | `LocalBacktestEngine` over local historical data |
| `GET /api/v1/trading/live-readiness` | Live readiness report | Local evaluator; REAL remains hard-locked regardless of score |
| `GET /api/v1/system/diagnostics` | Backend/system diagnostic report | Local diagnostics plus independent broker diagnostics |
| `POST /api/v1/trading/broker-dry-run` | Backend broker dry-run | Native connector contract test in PRACTICE; no simulated success presented as broker evidence |
| `GET /api/v1/market/iqair` | External air-quality utility | Remove from trading runtime unless a separately justified feature requires it |

## 3. WebSocket contract inventory

Current ViewModel opens three backend channels through `BackendConnectorClient`:
- Market tick stream: candle/tick updates.
- Signal stream: backend-generated signal DTOs.
- System stream: connector status, live authorization and unresolved-order/model-drift counters.

Migration:
- Market feed must come from a proven broker/market-data source or be explicitly marked as local simulation. Never relabel synthetic candles as live market data.
- Signal stream is unnecessary once signal generation is local. UI observes local StateFlows.
- System stream is replaced by local diagnostics/session state and broker connector events.
- No internal application WebSocket remains in the final APK.

## 4. Existing local implementation — reuse, do not rewrite blindly

Already present in the Android tree:
- `TechnicalAnalysisEngine.kt`
- `SignalEngine.kt`
- `RiskManagementEngine.kt`
- `LocalStrategySelectorEngine.kt`
- `MultiTimeframeLocalEngine.kt`
- `LocalBacktestEngine.kt`
- `MarketSimulationEngine.kt`
- `PerformanceAnalyticsEngine.kt`
- `LiveReadinessEvaluator.kt`
- `SystemDiagnosticsRunner.kt`
- `LocalTradingRepository.kt`
- `TradingDatabase.kt`
- `SecureCredentialVault.kt`

The first porting task should be parity tests and dependency separation, not replacing these engines with new implementations.

## 5. Important gaps discovered before code migration

1. `TradingViewModel` still injects `BackendConnectorClient` directly and owns transport orchestration. Introduce interfaces/use-cases so UI state no longer depends on FastAPI.
2. `startMarketStream()` starts with generated local candles and then optionally replaces them with backend history. The stream falls back to synthetic simulation after WebSocket failure. This is acceptable only when the selected mode and UI explicitly identify SIMULATION; it must never be interpreted as broker/live market data.
3. `runTradePipeline()` can submit orders to FastAPI when backend health and URL are available. Native migration must preserve durable intent/idempotency and UNKNOWN-on-uncertain-ack semantics before this route is removed.
4. The current Room schema is not yet the complete accounting/order ledger described by the standalone architecture. It has basic trade logs/cache, but needs durable order intents, broker order identifiers, lifecycle events, settlement evidence, reconciliation records, capital epochs and audit events before backend deletion.
5. `SecureCredentialVault` currently contains backend URL/WS URL and backend token settings. These are migration targets; broker credentials must remain memory-only by default or use explicitly enabled Android Keystore-backed local storage.
6. ML registry/training/drift/promote/rollback are backend-dependent. The local model metadata, artifact format, inference runtime and parity requirements must be designed before removing these routes.
7. `app/build.gradle.kts` currently includes Retrofit and Moshi converter. Keep OkHttp/Moshi where needed for the direct broker connector; remove Retrofit only after zero call sites remain.
8. `AndroidManifest.xml` currently sets `android:allowBackup="true"`. Review backup rules and exclude credential material, broker session material, and sensitive trading state as appropriate before release.

## 6. Suggested migration order

| Step | Scope | Exit condition |
|---|---|---|
| A1 | Freeze REST/WS contracts and this inventory | Every Android backend call has an owner and destination |
| A2 | Extract local interfaces/use-cases from ViewModel | ViewModel no longer imports Retrofit DTOs or backend client directly |
| B1 | Local market repository and explicit data provenance | SIMULATION and broker market data cannot be confused |
| B2 | Local strategy/analysis/MTF parity | Deterministic fixtures match approved Python behavior |
| C1 | Room order intent + lifecycle + settlement schema | Restart/recovery and duplicate prevention tests pass |
| C2 | Local risk/accounting/reconciliation services | Broker facts are source of truth; no inferred settlement |
| D1 | PRACTICE-only direct connector proof | Authentication, account identity, candles, order ack, settlement and reconciliation verified |
| E1 | Replace screens/ViewModels with local repositories | No runtime FastAPI REST/WS references |
| F1 | Remove Retrofit and backend-only config/code | Static search finds no runtime backend dependencies |
| F2 | Remove Python backend/runtime and backend CI only after parity | Required Android and backend parity tests pass |
| G1 | Build/test/inspect APK | Standalone acceptance criteria in `ANDROID_STANDALONE_NO_FASTAPI.md` pass |

## 7. Non-negotiable invariants

- Do not remove backend files before local parity and tests are complete.
- Do not submit a PRACTICE order until the native connector is independently proven.
- Do not infer Broker acceptance or settlement from a local event or HTTP success alone.
- Persist order intent and idempotency key before network submission.
- Uncertain submission result becomes UNKNOWN; do not retry blindly.
- SIMULATION and PRACTICE records remain isolated.
- REAL stays hard-locked in UI, domain policy and connector.
- No cloud database, Firebase sync, Replit runtime, FastAPI process or internal app REST/WebSocket in the final APK.


## 8. Local order execution durability checkpoint

The initial Room ledger has been supplemented with `LocalOrderExecutionCoordinator`:
- The caller must supply a stable idempotency key for a logical order request. A retry of the same logical request must reuse that key; generating a fresh key for each retry is not permitted.
- The coordinator rejects `REAL` and currently accepts only `SIMULATION` or `PRACTICE` order intents.
- Intent plus initial lifecycle event are inserted in one Room transaction before the caller may start network submission.
- State transition and lifecycle event are written atomically.
- Broker acceptance is only allowed from `SUBMISSION_SENT`, and requires a nonblank broker order ID.
- An uncertain submission is moved to `UNKNOWN`; this component never retries a broker request.
- On startup, any order left in `SUBMISSION_SENT` / legacy `SUBMITTED` is changed to `UNKNOWN` with a recovery event. The app must reconcile it against broker evidence before any new order can be considered.

Robolectric tests were added for duplicate idempotency keys, guarded state transitions, uncertain submission handling, broker acceptance ordering, settlement uniqueness, REAL-mode rejection and startup recovery.

Important limitation: this durability layer is not yet injected into `TradingViewModel.runTradePipeline()`. It is a tested-by-source candidate component, but no successful Gradle/CI test result is available yet. Do not treat it as active protection for current order submission until wiring and build verification are complete.
