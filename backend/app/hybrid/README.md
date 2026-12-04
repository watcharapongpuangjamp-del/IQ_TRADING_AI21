# Base AI Hybrid Module (PRACTICE milestone)

Provider-neutral boundary around independent IQ Option libraries: `iqair==1.0.0`
and `iq-core==1.0.11`.

## Safety and isolation

- PRACTICE only; no REAL account mode or REAL execution path exists in this contract.
- One active provider/session at a time. Provider clients and mutable session state are isolated.
- Each adapter normalizes provider entities at the edge.
- Failed login or PRACTICE verification triggers best-effort cleanup.
- Source inspection and mocked tests do not prove live broker compatibility.

## iq-core read-only adapter

- Authenticates, selects `AccountType.PRACTICE`, verifies active account and balance.
- Instantiates `CandleService(websocket)` and `InstrumentService(websocket)`.
- Exposes normalized assets, candles and balance. It does not submit orders.
- Naive candle timestamps require an explicit source timezone; backend hosts should run UTC.

## Market data pipeline

`CandleCache` is a bounded, thread-safe in-memory cache keyed by provider, asset and
timeframe. It deduplicates by timestamp and retains the most recent configured number
of candles per series.

`MarketDataPipeline` validates one series at a time, orders candles chronologically,
checks OHLC consistency, rejects naive/future timestamps, detects duplicates and gaps,
and scores quality from 0..100. Strategy eligibility requires the configured history
length and quality threshold (defaults: 20 candles and score 90). Fatal timestamp/OHLC
errors always block strategy use.

This is an in-memory process cache, not persistent storage. Restarting the backend clears
it. It must not be treated as a substitute for the app's local SQL persistence.

## Health and data limitations

The health monitor distinguishes connection loss, API error, no data, stale data and
available data. iq-core CandleService may swallow exceptions and return an empty list;
without an explicit upstream error signal, that case is classified as NO_DATA and must
not be interpreted as a confirmed closed market.

## API source assessment

- `iqair==1.0.0`: primary Python IQ Option candidate; existing backend connector retained.
- `iq-core==1.0.11`: secondary async Python candidate; read-only Practice adapter implemented.
- `ejtraderiq-js`: separate Node.js runtime candidate, not imported into Python.
- `iqoptionapi`: legacy synchronous/threaded reference; requires protocol and concurrency validation.
- `BinaryOptionsTools-v2`: supplied source labels IQ Option support as roadmap; excluded from IQ Option adapter.

## Validation status

Pipeline tests are deterministic unit tests. They do not authenticate to IQ Option or
prove live candle delivery. Broker execution and settlement remain disabled in the
hybrid contract pending subsequent validation.
