# fx-iqoption 1.0.16 integration assessment

## Decision

Do **not** vendor or add `fx-iqoption==1.0.16` as a runtime dependency in this application at this stage. Keep the repository's native asynchronous `IQOptionBrokerConnector` as the only IQ Option execution adapter while using the uploaded source distribution as a protocol/reference comparison.

This is a deliberate security and runtime-compatibility decision, not a claim that the package cannot communicate with IQ Option.

## Findings from the supplied source distribution

- Distribution metadata identifies the project as `fx-iqoption` version `1.0.16`.
- `setup.py` declares only `pylint`, `requests`, and `websocket-client>=0.56`.
- `fxiqoption/easyapi.py` imports `pandas` and `dateutil.tz`, neither of which is declared by the package metadata. Importing that module in a clean environment can therefore fail.
- `fxiqoption/api.py` sets `requests.Session.verify = False`, disabling TLS certificate verification for its HTTP session. This is unacceptable for a connector handling account credentials and session cookies.
- `fxiqoption/global_value.py` stores mutable connection-wide values such as `SSID` and `balance_id` at module scope. `stable_api.py` and the WebSocket channel modules use this shared state, which is unsafe for isolated concurrent connector instances.
- The library uses synchronous `requests` and `websocket-client` APIs and contains blocking waits/polling. Calling it directly from the FastAPI async event loop could stall unrelated requests and streams.
- The package exposes useful reference operations for balances, candles, binary/turbo orders, and settlement checks. Their presence in source code does not prove compatibility with the current broker server.

## Existing repository implementation

The current `backend/app/connectors/iqoption_broker.py` already implements the repository's `BrokerConnector` contract using async HTTP/WebSocket transport. It has:
- explicit rejection of any balance mode other than `PRACTICE`;
- strict selection of balance `type == 4`, refusing to fall back to REAL balance `type == 1`;
- `live_authorized == False`;
- injectable HTTP and WebSocket transports for deterministic tests;
- asynchronous market data, order submission, and settlement reconciliation.

The new package does not currently provide a demonstrated capability that justifies replacing this implementation.

## Integration boundary

1. Do not add `fx-iqoption` to backend or Android runtime dependencies.
2. Do not import or execute its order methods from the application.
3. Keep all broker execution behind `BrokerConnector`, the Practice guard, risk checks, and the execution engine.
4. Preserve TLS certificate verification.
5. Keep SQLite as the local persistence boundary; do not add package sync, remote persistence, or external data export.
6. Reconsider a library-backed adapter only after its TLS behavior is fixed, dependencies are complete, shared state is removed, blocking calls are isolated, and contract tests pass against a Practice account.

## Validation status

This assessment is based on static inspection of the supplied source archive and the repository's current source. No broker login, OTP, live WebSocket session, or Practice order was executed as part of this change. Server compatibility remains unverified.
