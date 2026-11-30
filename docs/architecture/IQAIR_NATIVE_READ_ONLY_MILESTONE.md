# IQ Option Native PRACTICE Read-only Milestone

## Implemented in the feature branch

The following Kotlin components have been added:

- `IqOptionHttpLoginClient`: HTTPS form login to the package-documented v2 endpoint, secure SSID cookie extraction, no redirect following, bounded OkHttp timeouts, no raw response-body logging.
- `IqOptionWebSocketTransport`: WSS-only transport, standard OkHttp TLS validation, fixed host/path allowlist, request IDs, bounded inbound queue, finite open timeout.
- `IqOptionReadOnlySessionProtocol`: SSID channel handshake, waits for both `timeSync` and `profile`, parses the profile balance list, requires exactly one type-4 PRACTICE balance, requests the `get-balances` message and parses amount/currency.
- `IqOptionPracticeReadOnlyGateway`: composes the above components, checks the profile PRACTICE balance ID against the broker balance response, converts major units to currency-specific minor units, and exposes a verified PRACTICE session to the application.
- `TradingViewModel` / `AppNavigation`: injects the native read-only gateway and routes the existing Connect Practice UI to it.
- `SettingsDocsScreen`: describes the actual read-only scope.

## Explicitly disabled

This milestone does not implement or enable:

- MFA/OTP challenge completion; unsupported challenge responses are surfaced instead of bypassed.
- Instrument catalogue discovery.
- Historical candle retrieval or streaming.
- CALL/PUT order submission.
- Order status polling or settlement.
- Automatic trading.

The gateway returns an empty instrument/candle list and rejects order submission with `READ_ONLY_CONNECTOR`. This is intentional.

## PRACTICE verification

The connector uses the source-derived profile balance type mapping:
- type 4 = PRACTICE
- type 1 = REAL

The application does not expose a REAL selection. A session is published only if:
1. HTTPS login returns a secure `ssid` cookie valid for the IQ Option WebSocket host.
2. WSS connection succeeds with default TLS certificate and hostname validation.
3. SSID is accepted and both `timeSync` and a profile event are received.
4. The profile contains exactly one balance with type 4.
5. The `balances` response contains exactly one record matching that PRACTICE balance ID.
6. The balance amount and three-letter currency are valid and can be represented in currency-specific minor units.
7. `PracticeSessionGate` accepts the resulting session.

A successful HTTPS response or an open WebSocket alone never means the app is connected.

## Security notes

- No trust-all TLS manager or hostname bypass is installed.
- The WebSocket endpoint is pinned to `wss://iqoption.com/echo/websocket`.
- The SSID and password are not logged or written to Room.
- The password is passed as a mutable char array from the controller and wiped by the controller. OkHttp form encoding currently requires a short-lived immutable String; this is a known JVM memory limitation and should be replaced with a custom byte-array request body if stricter zeroization is required.
- Remembered credentials are optional and stored through the existing Android Keystore-backed vault only when the UI opt-in is enabled.

## Verification status

Unit tests were added for:
- secure SSID cookie domain and Secure attribute validation;
- profile parsing, nested result payload, missing PRACTICE balance and ambiguous multiple PRACTICE balances;
- balance amount/currency parsing;
- currency-specific minor-unit conversion;
- WebSocket endpoint allowlisting.

GitHub Actions run status must be checked for the latest commit before describing these tests or APK build as passed. No real IQ Option login has yet been performed by this repository. The package is unofficial and backend protocol compatibility remains unverified.

## Next implementation milestone

1. Validate the current branch build and unit tests.
2. Add sanitized, manually captured PRACTICE response fixtures to confirm the live response envelopes.
3. Implement instrument metadata parsing for one selected instrument category.
4. Implement historical candle request/response parsing with OHLC, timestamp, timeframe, and source validation.
5. Connect verified candles to the existing local SignalEngine and technical-analysis pipeline.
6. Only after those steps, plan a separate gated PRACTICE execution milestone.
