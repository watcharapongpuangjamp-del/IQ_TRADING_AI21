# Base AI Hybrid Module (PRACTICE milestone)

This package establishes a provider-neutral boundary around independent IQ Option
libraries: `iqair==1.0.0` and `iq-core==1.0.11`.

## Design rules

- PRACTICE only. The initial contract has no REAL account mode or REAL execution path.
- One active provider/session at a time. Disconnect the current provider before
  selecting another. No client, WebSocket, token, profile, or mutable response state
  is shared between adapters.
- Each adapter imports its own upstream package and normalizes data at the boundary.
- The AI/strategy layer must consume only `UnifiedBroker`, never provider internals.
- No API package source is copied or merged into this repository.
- A failed login or PRACTICE verification triggers best-effort adapter cleanup.
- Capability declarations are not proof of live broker compatibility.

## API package assessment

| Package | Platform / runtime | Evidence in supplied source | Hybrid decision |
|---|---|---|---|
| iqair 1.0.0 | IQ Option, Python | Client, account-mode switching, balance, asset metadata, candles/streams, broker trade wrapper, trade state/P&L and close methods. README describes several modes as live-verified. | Primary candidate. Existing backend connector already wraps it; keep isolated. Live verification in this project is still pending. |
| iq-core 1.0.11 | IQ Option, Python async | Auth/profile/account services; explicit PRACTICE account switch and active-account lookup; binary, digital, blitz and forex trade services; candle and instrument services. | Secondary candidate. PRACTICE login/account verification is implemented in adapter; candle/order normalization and integration tests remain pending. |
| ejtraderiq-js | IQ Option, JavaScript / Node.js | JS login, accountType selection, candles, trade(), close(), balance and binary/digital selectors in source and README. | Do not import into Python. Consider only as a separately supervised Node.js adapter/process after security and protocol review. |
| iqoptionapi | IQ Option, Python, older synchronous/threaded design | IQ_Option client, account/balance methods, active/instrument discovery, candles, binary/digital order channels, position/history channels. Source includes polling loops and broad exception handling. | Legacy fallback/reference only. Requires timeout, reconnect, thread-safety and current-protocol testing before any adapter. |
| BinaryOptionsTools-v2 | PocketOption full support; CloseOption and ExpertOption partial; IQ Option roadmap | README explicitly labels IQ Option as “On Roadmap”; Python/Node bindings over Rust core and extensive PocketOption tests. | Exclude from IQ Option provider adapters. Revisit only if a separate PocketOption provider is intentionally added. |

## Current implementation status

| Area | iqair | iq-core |
|---|---|---|
| Separate adapter | Delegates to existing PRACTICE connector | Dedicated adapter with account selection |
| Login | Existing connector | Implemented using AuthService |
| PRACTICE verification | Existing connector verifies mode and balance | Checks active account type and finite balance |
| Balance | Delegated to existing connector | Implemented after PRACTICE verification |
| Candles | Delegated to existing connector | Not yet normalized |
| Order execution / settlement | Existing connector has methods, not yet exposed by hybrid contract | Upstream services exist; adapter methods not yet exposed |
| REAL execution | Not present in hybrid contract | Not present in hybrid contract |

## Known risks from source inspection

- `iqoptionapi` contains synchronous busy-wait/polling patterns and broad exception
  suppression. A direct call from the async backend could block its event loop.
- `ejtraderiq-js` is a separate runtime and must not share WebSocket/session objects
  with Python adapters.
- `iq-core` trade-status service returns a false/empty result for some exceptions;
  the adapter must preserve transport errors separately from “not found”.
- The supplied BinaryOptionsTools-v2 README does not support an IQ Option integration
  claim. Its IQ Option support is listed as roadmap only.

The existing backend connector is retained unchanged. This milestone is an
architectural extraction and source review, not a claim that broker execution has
passed live Practice tests.

## Next validation gates

1. Add mocked tests for failed verification cleanup and provider isolation.
2. Validate iq-core candle timestamps/OHLC and instrument identity normalization.
3. Define explicit order acknowledgement, open/pending/closed/settled states and
   distinguish “not found” from transport/API failure.
4. Add opt-in Practice execution tests only after read-only connection and market
   data tests pass.


## Milestone 2: normalized domain boundary

Added provider-neutral models in `models.py`:

- `Asset`: provider-scoped identity, symbol, market kind and availability.
- `Candle`: Decimal OHLC values, timeframe and timezone-aware timestamp.
- `Payout`: percentage rate with market type, expiry and observation time.
- `OrderSnapshot`: stable order identity, lifecycle state, amount, direction and P&L.

Pure conversion helpers in `normalizers.py` currently cover inspected iq-core Candle
and Instrument entities, iqair Candle payloads and iqair Position / iq-core
TradeResult lifecycle records.

### Normalization constraints

- Provider IDs are namespaced by provider; identical numeric IDs from two APIs are
  not assumed to identify the same asset or order.
- Candle timestamps are converted to timezone-aware UTC. The iq-core Candle entity
  itself uses a naive `datetime.fromtimestamp()`; conversion therefore uses the
  host-local timezone semantics of the source object before converting to UTC.
- OHLC consistency and positive timeframe are validated at model construction.
- iqair `closed` positions map to WON/LOST only when the close reason supports it;
  other closed reasons map to CLOSED, not a guessed win/loss.
- iq-core TradeResult represents a completed trade and maps WIN/LOOSE/DRAW to
  terminal lifecycle states.
- Payout is represented in percentage points (for example, 85 means 85%). No
  cross-provider payout adapter has been enabled yet because source methods use
  different payloads and expiry semantics.

### Not implemented yet

The normalized models do not imply that order submission is enabled. The hybrid
UnifiedBroker protocol still exposes only session, balance and candle methods.
No automatic retry is allowed for order submission until idempotency and
post-timeout reconciliation are implemented. Live Practice order acceptance,
status polling and settlement remain unverified.
