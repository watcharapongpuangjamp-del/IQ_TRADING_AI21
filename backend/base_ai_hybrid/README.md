# Base AI Hybrid Module — PRACTICE Foundation

This is a new integration layer around the two supplied IQ Option packages:
- iqair==1.0.0, through IqairPracticeAdapter
- iq-core==1.0.11, through IqCorePracticeAdapter

The upstream package source is imported as a dependency, not copied or merged. Each provider has its own adapter and private session/client state.

## Session isolation
- The factory selects one provider adapter at a time.
- A runtime registry rejects a second provider while another adapter owns the session.
- Connecting explicitly selects PRACTICE and verifies the broker-reported active account.
- No REAL account selection method is exposed by either adapter.
- Close/logout the active provider before selecting the other provider.
- Important: the supplied iqair package uses module-level global session/balance state. Do not run this adapter concurrently in the same Python process with another independent iqair/IQOptionClient session. If the existing connector must remain active, isolate this adapter in a separate worker process until a shared session owner is designed.

## Implemented foundation
- isolated provider adapters with lazy imports
- PRACTICE account selection and server-side mode verification
- PRACTICE balance reads
- historical candle retrieval
- one-provider-at-a-time session ownership
- order permission gate disabled by default

## Intentionally not implemented yet
Order submission is not wired. Even if allow_practice_orders is explicitly enabled, submit_order currently raises NotImplementedError until each provider's product/expiry mapping, broker acceptance, order ID tracking, status, close and settlement reconciliation are tested separately.

Also not yet verified: actual login with the user's Practice account, asset/payout mapping, streaming/reconnect behavior, and Android integration.

Package documentation claims are not treated as proof of successful tests against this project's account.
