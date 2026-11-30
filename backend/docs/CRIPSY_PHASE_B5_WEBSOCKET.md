# Cripsy Practice Native Tick WebSocket — Phase B5

## Route

The existing authenticated route is reused:

`/ws/market/{instrument}?timeframe=1m`

For the Cripsy connector only, the route now switches to a native tick event contract. It does not use the legacy simulation candle/payout payload.

## Event contract

Each message is JSON with:

- `type: cripsy_tick`
- `source: CRIPSY_NATIVE`
- `account_type: PRACTICE`
- `instrument`: exact native broker symbol
- `tick`: native `price`, optional `bid` / `ask`, and epoch-millisecond `at_ms`

No `candle` or `payout_rate` field is emitted for Cripsy events. The backend collects ticks in repeated 0.5-second bounded calls to the synchronous Cripsy client and forwards unseen timestamps. This is a continuous app-facing WebSocket feed, but the upstream native library is polled in short windows rather than held as a single persistent socket subscription.

## Practice and symbol validation

- WebSocket bearer authentication is checked before accepting the connection.
- The backend confirms the active balance/session is Practice.
- The requested symbol must exactly match an entry in the broker's native asset catalog and have status `Open`.
- Each tick collection revalidates the Practice balance/session through the connector.
- Duplicate tick payloads and out-of-order timestamps are not forwarded.
- A Practice heartbeat is sent every 10 seconds during quiet markets so broken connections can be detected even when no ticks arrive.
- A disconnected or changed account closes the stream; it is not switched to Real.

## Android behavior

- The existing market WebSocket parser accepts the new Cripsy event envelope.
- Android ignores messages unless source is `CRIPSY_NATIVE`, account type is `PRACTICE`, and symbol matches the selected instrument.
- Native ticks update the latest tick snapshot and market price.
- Android aggregates ticks into OHLC candles using the selected 1m / 5m / 15m timeframe bucket and feeds the existing technical analysis pipeline.
- If the Cripsy WebSocket exhausts reconnect attempts, Android stays offline/REST-only. It does not start the local synthetic simulation loop.

## Execution safety

- Cripsy remains read-only. The Android auto-trade guard and trade-pipeline guard remain in force.
- The stream is data-only; it contains no order submission capability.
- The generic non-Cripsy WebSocket contract and its simulation behavior remain unchanged.

## Validation status

An offline FastAPI WebSocket test asserts that the Cripsy route emits native Practice tick data and does not emit synthetic candle or payout fields. A live Practice connection and Android APK build/device test have not yet been completed.
