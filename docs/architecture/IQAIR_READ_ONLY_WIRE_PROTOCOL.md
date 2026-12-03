# IQAir 1.0.0 — Read-only PRACTICE Wire-Protocol Mapping

This is a source-derived mapping from the user-provided `iqair-1.0.0.tar`. It is an implementation reference, not a claim that the current IQ Option backend will accept these messages unchanged. The backend is undocumented and may change.

## Authentication and WebSocket establishment

Source flow in `iqair/api.py`:

1. Create an HTTPS session for `https://iqoption.com/api`.
2. Obtain a login response through `POST https://auth.iqoption.com/api/v2/login` using `identifier` and `password` form data (see `iqair/http/login.py`).
3. Extract the `ssid` cookie from the successful response.
4. Establish WebSocket at `wss://iqoption.com/echo/websocket`.
5. Send the SSID over the WebSocket using the channel name `ssid`.
6. Wait for the `timeSync` event before treating the transport as ready.

The supplied Python implementation disables TLS verification for both HTTPS and WSS. Native implementation must not reproduce this. Login response status, challenge requirements, cookie attributes, WebSocket upgrade, SSID acknowledgement, and time-sync must all be explicitly validated.

### WebSocket request envelope

The low-level sender in `iqair/api.py` serializes requests with this envelope:

```json
{
  "name": "<channel-name>",
  "msg": "<message-or-object>",
  "request_id": "<unique-request-id>"
}
```

The package auto-generates request IDs for requests that omit one. The source comments report that the server deduplicates/rejects reused request IDs. Native implementation must generate a unique ID per request and correlate responses by ID where the response protocol provides it. Do not rely on a single global response slot.

## PRACTICE selection and verification

Source behavior in `iqair/client.py`:

- Fetch profile data and inspect its `balances` array.
- Type `4` is mapped to PRACTICE.
- Type `1` is mapped to REAL.
- Select the PRACTICE balance ID, then read profile data again.
- `get_balance_mode()` maps the selected balance ID back to its type.
- `get_balances()` sends a `get-balances` request; `get_balance()` selects the record matching the active balance ID and returns its amount.
- Currency is read from the selected balance record.

The Kotlin adapter must treat the profile's balance type and selected balance ID as authoritative evidence. If type 4 cannot be established, disconnect. No REAL balance ID or REAL selector should be exposed to the UI or model.

## Read-only data request shapes

### Balances

Source: `iqair/ws/chanels/get_balances.py`.

```json
{
  "name": "sendMessage",
  "msg": {
    "name": "get-balances",
    "version": "1.0"
  },
  "request_id": "<unique>"
}
```

Response parsing must be based on captured/verified response fixtures and strict schema checks. The package's client reads the returned `msg` array and matches by balance ID.

### Historical candles

Source: `iqair/ws/chanels/candles.py`.

```json
{
  "name": "sendMessage",
  "msg": {
    "name": "get-candles",
    "version": "2.0",
    "body": {
      "active_id": 1,
      "size": 60,
      "to": 1700000000,
      "count": 100,
      "": 1
    }
  },
  "request_id": "<unique>"
}
```

The example values are illustrative only. The empty-string key is present in the supplied Python source and must not be silently removed without protocol verification. Candle timestamps in the response need conversion and validation before insertion into the local market-data store.

### Asset metadata

Source: `IQOptionClient.get_asset_metadata()` in `iqair/client.py`.

The method combines several product-specific sources: turbo/binary initialization, digital underlying data, and marginal forex/CFD/crypto instrument data. The first Android milestone should scope to the instrument category needed for the user's chosen test strategy rather than importing all trading modes.

## Implementation rules for the Kotlin transport

- Use a maintained Android HTTP/WebSocket client with normal platform trust validation.
- Keep authentication and socket work off the UI thread.
- Use request IDs, a pending-request map, finite timeouts, and cancellation.
- Parse WebSocket messages as JSON objects; validate `name`, `msg`, and `request_id` types before dispatch.
- Redact login body, cookies, SSID, tokens, and authentication responses from logs.
- Bound message queues and disconnect/reconnect loops.
- On reconnect, invalidate the old session and re-authenticate; never assume the previous balance ID or SSID remains valid.
- Read the profile again after account selection and verify type 4 before publishing CONNECTED_PRACTICE.
- Do not enable any order channel in this read-only milestone.

## Evidence still required before implementation can be marked verified

The archive provides source-level request builders but not a guaranteed current protocol contract. Capture sanitized PRACTICE-only response fixtures from a test account (with all credentials, cookies, SSIDs, tokens and personal identifiers removed) or perform controlled tests using the wrapper's own gated read-only tests. Verify:
- successful login and challenge response variants;
- SSID acknowledgement and timeSync;
- profile balance schema and type mapping;
- balance response schema and currency field;
- instrument metadata response shape;
- candle response shape, units, timestamp semantics, and ordering;
- connection-close and reconnect behavior.

Do not submit any order while collecting read-only fixtures.
