# Base AI Hybrid Module (PRACTICE milestone)

Provider-neutral boundary around independent IQ Option libraries: `iqair==1.0.0`
and `iq-core==1.0.11`.

## Safety and isolation

- PRACTICE only; no REAL account mode or REAL execution path exists in this contract.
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
pipeline, health monitor and feature builder. It returns a single snapshot containing
provider/asset/timeframe, quality result, health state, optional features and error details.
Features are constructed only when both the data quality gate and freshness monitor pass.
No order execution path is exposed.

## API source assessment

- `iqair==1.0.0`: primary Python IQ Option candidate; existing backend connector retained.
- `iq-core==1.0.11`: secondary async Python candidate; read-only Practice adapter implemented.
- `ejtraderiq-js`: separate Node.js runtime candidate, not imported into Python.
- `iqoptionapi`: legacy synchronous/threaded reference; requires protocol and concurrency validation.
- `BinaryOptionsTools-v2`: supplied source labels IQ Option support as roadmap; excluded from IQ Option adapter.

## Validation status

Unit tests are mocked and deterministic. They do not authenticate to IQ Option, prove
live candle delivery, or execute Practice orders. Broker execution and settlement remain
disabled in the hybrid contract pending further validation.
