# Base AI Hybrid Module (PRACTICE milestone)

This package establishes a clean, provider-neutral boundary around two independent
IQ Option Python libraries: `iqair==1.0.0` and `iq-core==1.0.11`.

## Design rules

- PRACTICE only. The initial contract has no REAL account mode or REAL execution path.
- One active provider/session at a time. Disconnect the current provider before
  selecting another. No client, WebSocket, token, profile, or mutable response state
  is shared between adapters.
- Each adapter imports its own upstream package and normalizes data at the boundary.
- The AI/strategy layer must consume only `UnifiedBroker`, never provider internals.
- No API package source is copied or merged into this repository.
- iq-core is optional and remains fail-closed until account selection and balance
  verification are proven against a PRACTICE account.

## Current implementation status

| Area | iqair | iq-core |
|---|---|---|
| Separate adapter | Delegates to existing PRACTICE connector | Scaffold |
| Login | Existing connector | Login call inspected; adapter deliberately blocks after login |
| PRACTICE verification | Existing connector verifies mode and balance | Not yet implemented |
| Balance / candles | Delegated to existing connector | Disabled pending verification |
| Order execution | Not exposed through this initial adapter contract | Disabled |
| REAL execution | Not present | Not present |

The existing backend connector is retained unchanged. This milestone is an
architectural extraction, not a claim that broker execution has passed live tests.

## Next validation gates

1. Unit-test session ownership, provider isolation, and PRACTICE-only behavior.
2. Inspect iq-core account service implementation and establish a server-confirmed
   PRACTICE account selection flow before implementing its adapter.
3. Normalize asset, candle, payout, order acknowledgement, status, and settlement
   models only after each upstream method has been verified.
4. Add opt-in Practice execution tests only after read-only connection tests pass.
