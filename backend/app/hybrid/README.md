# Base AI Hybrid Module (PRACTICE milestone)

Provider-neutral boundary around independent IQ Option libraries: `iqair==1.0.0`
and `iq-core==1.0.11`.

## Safety and isolation

- PRACTICE only; the hybrid risk engine rejects any account mode other than PRACTICE.
- One active provider/session at a time. Provider clients and mutable session state are isolated.
- Each adapter normalizes provider entities at the edge.
- Failed login or PRACTICE verification triggers best-effort cleanup.
- Source inspection and mocked tests do not prove live broker compatibility.

## Read-only iq-core adapter

Authenticates, selects and verifies `AccountType.PRACTICE`; exposes normalized balance,
assets and candles. It does not submit orders. Naive candle timestamps require an explicit
source timezone; backend hosts should run UTC.

## Market data pipeline

`CandleCache` is a bounded, thread-safe in-memory cache keyed by provider, asset and
timeframe. `MarketDataPipeline` validates OHLC, timestamps, duplicates, gaps and latest
candle freshness. Default strategy eligibility requires 20 candles and quality score 90.
The cache is volatile process memory, not persistent storage or a replacement for local SQL.

## AI feature and signal gateway

`FeatureBuilder` accepts only quality-gated batches and builds deterministic baseline
features (one-period return, five-period mean return, realized volatility, moving averages,
spread and momentum). `SignalGateway` validates provider, asset, timeframe, confidence,
model ID, timestamp, expiry and data-quality context. It has no broker dependency and
cannot submit orders. A validated signal is not authorization to trade.

## End-to-end read-only market data service

`HybridMarketDataService` coordinates the active verified Practice adapter, candle
pipeline, health monitor and feature builder. It returns a snapshot containing provider,
asset/timeframe, quality, health state, optional features and error details. Features are
built only when both data quality and freshness checks pass.

## Decision and risk layer

`RiskEngine` uses Decimal arithmetic and configurable limits for per-trade stake,
aggregate open exposure, daily realized loss, equity drawdown, consecutive losses,
minimum balance and minimum payout. It rejects non-PRACTICE account mode and returns a
bounded `TradeIntent` only when every guard passes.

`DecisionCoordinator` requires a validated non-HOLD AI signal before invoking the risk
engine. It combines signal and portfolio checks but has no broker dependency and cannot
place an order. An approved intent is a proposal for a later, separately authorized
execution layer, not an order submission.

## API source assessment

- `iqair==1.0.0`: primary Python IQ Option candidate; existing backend connector retained.
- `iq-core==1.0.11`: secondary async Python candidate; read-only Practice adapter implemented.
- `ejtraderiq-js`: separate Node.js runtime candidate, not imported into Python.
- `iqoptionapi`: legacy synchronous/threaded reference; requires protocol and concurrency validation.
- `BinaryOptionsTools-v2`: supplied source labels IQ Option support as roadmap; excluded from IQ Option adapter.

## Validation status

Unit tests are mocked and deterministic. They do not authenticate to IQ Option, prove
live candle delivery, or execute Practice orders. Broker execution and settlement remain
disabled in the hybrid contract pending further validation. GitHub Actions status must be
checked independently; a commit existing is not evidence that its tests passed.


## Strategy, model inference and ensemble

`StrategyRegistry` registers deterministic strategy implementations by unique ID.
`MomentumTrendStrategy` is a transparent baseline that compares moving-average spread
and momentum; it is not a trained model and should be treated as an experimental signal
source. Strategies return CALL/PUT/HOLD votes only.

`AIModel` is a provider-neutral inference protocol. `ModelInferenceService` accepts an
injected model implementation and validates its output through `SignalGateway`. It does
not make hidden network requests, load model weights, or claim to train a model.

`EnsembleEngine` combines directional strategy votes using confidence-weighted agreement.
Ties, no directional votes and insufficient agreement produce HOLD. This ensemble currently
aggregates strategy votes; model output still passes through the separate signal validation
and decision coordination path. It is not an ML ensemble trainer.

## Local decision dataset

`DecisionDataset` writes decision context and feature snapshots to a caller-selected
SQLite database. It records model/action/confidence, market identity, feature values and
strategy vote metadata, then permits one immutable outcome label (WIN/LOSS/DRAW/EXPIRED/
UNKNOWN) with optional decimal PnL. This is local persistence only; it does not send data
to cloud services. It does not itself train or update model weights. Outcome labels should
be populated only from verified settlement records, not from the model's prediction.


## Historical backtesting and adaptive validation

`BacktestEngine` is an offline simulator with explicit assumptions: signal at candle close,
entry at that close, settlement after a configured number of complete candles, fixed stake,
and binary payout. It reports trade count, wins/losses/draws, win rate, net PnL, profit factor,
maximum absolute peak-to-trough drawdown and expectancy. It has no broker connection.

The simulator builds features from candles up to and including the signal candle only;
future candles are used solely to settle the simulated outcome. It rejects mixed series and
duplicate timestamps. The current implementation does not model spread, slippage, latency,
payout changes, rejected orders or execution price differences. Results are research
estimates, not expected live performance.

`walk_forward_folds` creates chronological train/test windows without random shuffling.
Training and test windows are disjoint within each fold; rolling folds may reuse historical
observations as training data in later folds. Tune thresholds and adaptive weights only on
the training portion, then evaluate on the following test portion.

`AdaptiveWeighting` computes smoothed, bounded strategy weights from completed training
outcomes. These weights can be supplied to `EnsembleEngine`; unknown strategies default to
weight 1.0. Never calculate weights from the same test window used to report out-of-sample
performance. No automatic model-weight update or DQN training is implemented yet.


## Supervised model training and champion/challenger registry

`DecisionDataset.load_training_examples` exports only CALL/PUT decisions with WIN/LOSS
labels. It excludes unlabeled, DRAW, EXPIRED and UNKNOWN outcomes. It encodes the proposed
direction as input features; the binary target means whether that historical proposed
direction won, not a direct prediction of CALL versus PUT. Only verified settlement labels
should be written to this dataset.

`LogisticTrainingPipeline` is a dependency-free baseline binary classifier. It requires
a consistent feature schema, both classes and a minimum sample count; it normalizes
features using training-set statistics and trains with deterministic full-batch gradient
descent. Evaluate it on a separate chronological holdout set. This is supervised learning,
not reinforcement learning or DQN.

`LocalModelRegistry` stores model parameters and evaluation metrics in SQLite. The
`ChampionChallengerGate` compares champion and challenger on the same holdout sample count,
requires a minimum holdout size, a minimum log-loss improvement and no accuracy regression.
A passing report only marks a challenger eligible. Promotion remains an explicit separate
operation; initial champion selection requires manual approval.

The trainer does not yet convert its win-probability output into a CALL/PUT signal, nor
does it automatically replace the model used by `ModelInferenceService`. This separation
is intentional until calibration, directional selection, temporal validation and
paper-trading acceptance are implemented.


## Probability calibration and directional inference

`PlattCalibrator` fits a one-dimensional logistic calibration transform from held-out
raw probabilities and verified binary outcomes. Calibration requires both classes and a
minimum sample count. Fit it on a chronological calibration slice that was not used to
train the base model; do not fit calibration parameters on the final untouched test slice.

`DirectionalInferenceService` evaluates the same market feature snapshot twice, once
conditioned on CALL and once on PUT. It applies the fitted calibration, computes expected
value as `p_win * payout - (1 - p_win)`, and emits CALL/PUT only when the probability gap
and minimum expected-value gates both pass. Otherwise it emits HOLD. Payout is a configured
return ratio (for example 0.80 means 80% net return on a winning stake), not a broker quote.
This remains an experimental inference component: calibration quality, payout freshness,
and out-of-sample performance must be measured before any paper-trading acceptance.
It returns an `AISignal` only and has no broker/order dependency.


## Probability calibration and directional inference

`PlattCalibrator` fits a sigmoid mapping from raw classifier probabilities to calibrated
outcome probabilities. Fit it only on a chronological calibration slice that was not used
to train the base classifier. The fitted `PlattCalibration` is an explicit artifact; the
directional service requires it rather than silently treating raw model scores as calibrated.

`DirectionalInferenceService` evaluates the same market feature snapshot twice, once with
the CALL action encoding and once with PUT. It estimates the historical success probability
conditional on each proposed action, then computes binary-option expected value as
`p * payout - (1 - p)`, where payout is the net profit ratio on a winning stake. It emits
CALL or PUT only when the probability gap and expected-value gate pass; otherwise it emits
HOLD. This is a signal-generation component only. It does not validate market-data freshness
through `SignalGateway`, authorize a `TradeIntent`, or submit an order; callers must retain
those separate gates.

Calibration quality, temporal stability, and action-conditioned sample coverage still need
out-of-sample evaluation. A calibrated probability is not proof of profitable execution.


## Isolated paper trading

`PaperTradeSimulator` persists simulated binary-trade lifecycle state in a caller-selected
local SQLite database (shared in-memory mode is used by default for isolated tests). It
accepts non-HOLD signals, validates timestamps and monetary inputs, and settles only after
expiry using a caller-supplied exit price. It calculates simulated WIN/LOSS/DRAW and PnL.
It has no broker adapter, network calls or cloud storage.

Each trade retains the originating `model_id` from its `AISignal` and an optional
caller-supplied `strategy_id`. Existing SQLite ledgers are migrated additively when these
columns are absent; historical rows remain intact and are grouped under `UNASSIGNED`.
`performance()` returns overall metrics, while `performance_by(dimension)` supports
`provider`, `asset_id`, `timeframe_seconds`, `model_id` and `strategy_id`.
Unsupported grouping dimensions are rejected.

Metrics are computed from the persisted trade sequence and include settled/open counts,
wins/losses/draws, win rate, net PnL, profit factor, maximum absolute drawdown and
expectancy. Drawdown is calculated from cumulative realized PnL starting at zero, so it is
an absolute PnL drawdown rather than a percentage of account equity. Results are simulated
from supplied exit prices, not authoritative broker settlements. Do not copy these outcomes
into the training dataset as verified labels.


## Feature distribution drift monitor

`ModelDriftMonitor` compares a reference feature window with a recent window using
Population Stability Index (PSI) and standardized mean shift. Bin boundaries are derived
from the baseline only; the monitor fails closed on insufficient samples, non-finite values
or schema mismatch. A drift report is an observation and diagnostic signal only. It does
not disable trading, alter strategy weights, retrain a model, or replace the champion.
Thresholds should be validated against representative historical windows and false-alarm
rates before operational use.

## Paper-trading lifecycle status

`PaperTradeSimulator` persists simulated trades in a caller-selected local SQLite database
(default: shared in-memory mode for isolated tests). It rejects HOLD signals, enforces expiry
before settlement, and computes WIN/LOSS/DRAW and simulated PnL from caller-supplied exit
prices. `open_trades()` restores outstanding simulated positions after process restart;
`performance()` reports win rate, net PnL, profit factor, drawdown and expectancy.
This ledger does not consume an authoritative broker settlement stream. Its simulated
outcomes must not be treated as verified broker labels or automatically copied into the
training dataset. Use a file path for durable local storage; in-memory mode is volatile.


## Paper Champion/Challenger evaluation

`PaperEvaluationGate` compares two model IDs using settled rows from the local paper
ledger, scoped to one provider, asset, timeframe and explicit timezone-aware opening-time
window. It requires both models to meet the configured minimum sample count and requires
equal settled sample counts. It then checks challenger expectancy improvement and limits
the allowed increase in absolute PnL drawdown.

The report returns `eligible_for_next_test` and explicit rejection reasons. This is not
model promotion, not a live-routing decision and not a statistical guarantee. The gate does
not claim that equal counts make individual trades paired observations; it only enforces a
matched market/time scope and equal sample volume. Paper outcomes remain based on supplied
exit prices, not broker-confirmed settlements. A passing report permits only a separately
reviewed next test. Champion selection and runtime routing remain explicit manual actions.


## Read-only paper performance dashboard projection

`PaperDashboardService` builds a JSON-safe snapshot from `PaperTradeSimulator` for a
future API or Android presentation layer. It returns overall metrics, grouped metrics by
provider/asset/timeframe/model/strategy, and a bounded recent-trades list. Decimal values
are serialized as strings to avoid floating-point loss. An unbounded profit factor is
represented as `null` with `profit_factor_unbounded=true`, keeping the payload JSON-safe.

The projection is read-only and explicitly labels its source as
`LOCAL_SQLITE_PAPER_LEDGER` and `is_broker_data=false`. It is not yet mounted as a FastAPI
route or connected to the Android P&L screen. The existing P&L screen reports the app's
separate local trading repository/backend order data; it must not silently mix those
records with this isolated hybrid paper ledger. API/database wiring and a dedicated UI
surface require a later integration step with an explicit local database path.


## Read-only FastAPI endpoint

The backend exposes `GET /api/v1/hybrid/paper/performance` behind the existing Bearer
authentication dependency. It reads only the isolated `PaperTradeSimulator` database and
returns the dashboard projection; it does not create, settle, or submit trades. The optional
`recent_limit` query parameter is bounded to 1..200.

Configure the local ledger path with `HYBRID_PAPER_DATABASE_PATH` (default
`./data/hybrid_paper_trades.sqlite3`). This database is intentionally separate from the
legacy execution/order database configured by `DATABASE_URL`. Back up this file locally
if durable paper-trading history is required. Do not point both databases at the same file.

Example:
`GET /api/v1/hybrid/paper/performance?recent_limit=50`

The endpoint returns `source=LOCAL_SQLITE_PAPER_LEDGER` and `is_broker_data=false`.
It must not be merged into the existing execution P&L totals without a deliberate,
source-aware UI decision. It is read-only and does not expose a route for creating or
settling paper trades yet.
