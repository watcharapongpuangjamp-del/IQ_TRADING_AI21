from __future__ import annotations

import asyncio
import base64
import hashlib
import json
import os
import ssl
import struct
import time
import urllib.error
import urllib.request
import uuid
from typing import Any, Awaitable, Callable, Dict, List, Optional, Tuple

try:
    import httpx  # type: ignore
except ImportError:  # pragma: no cover - container fallback
    httpx = None

from app.connectors.base import BrokerConnector, ConnectorOrderResult
from app.connectors.simulation import INSTRUMENT_SPECS

IQ_LOGIN_URL = "https://auth.iqoption.com/api/v2/login"
IQ_VERIFY_2FA_URL = "https://auth.iqoption.com/api/v2/verify/2fa"
IQ_WS_URL = "wss://iqoption.com/echo/websocket"

PRIMARY_ACTIVE_IDS: Dict[str, int] = {
    "EUR/USD": 1,
    "EUR/USD-OTC": 76,
    "GBP/USD": 5,
    "GBP/USD-OTC": 77,
    "USD/JPY": 6,
    "USD/JPY-OTC": 79,
    "BTC/USD": 816,
    "XAU/USD": 74,
    "XAU/USD-OTC": 829,
}

OTC_ACTIVE_IDS: Dict[str, int] = {
    "EUR/USD": 76,
    "EUR/USD-OTC": 76,
    "GBP/USD": 77,
    "GBP/USD-OTC": 77,
    "USD/JPY": 79,
    "USD/JPY-OTC": 79,
    "BTC/USD": 816,
    "XAU/USD": 829,
    "XAU/USD-OTC": 829,
}


def normalize_iq_ticker(raw_name: str) -> str:
    clean = (raw_name or "").strip().upper()
    for prefix in ("FRONT.", "CRYPTO.", "FOREX.", "STOCKS.", "COMMODITIES."):
        if clean.startswith(prefix):
            clean = clean[len(prefix):]
    clean = (
        clean.replace("(OTC)", "-OTC")
        .replace(" OTC", "-OTC")
        .replace("/", "")
        .replace("_", "")
        .replace(" ", "")
    )
    while "--" in clean:
        clean = clean.replace("--", "-")
    return clean


def is_within_iq_schedule(schedule: Any, now_epoch_sec: int) -> bool:
    if not schedule:
        return True
    if not isinstance(schedule, list):
        return True
    for item in schedule:
        open_sec = -1
        close_sec = -1
        if isinstance(item, (list, tuple)) and len(item) >= 2:
            try:
                open_sec = int(item[0])
                close_sec = int(item[1])
            except (TypeError, ValueError):
                continue
        elif isinstance(item, dict):
            try:
                open_sec = int(item.get("open", -1))
                close_sec = int(item.get("close", -1))
            except (TypeError, ValueError):
                continue
        if open_sec > 10_000_000_000:
            open_sec //= 1000
        if close_sec > 10_000_000_000:
            close_sec //= 1000
        if open_sec > 0 and close_sec > open_sec and open_sec <= now_epoch_sec < close_sec:
            return True
    return False


class TwoFactorRequiredError(RuntimeError):
    """Raised when IQ Option requires a 2FA verification code before issuing ssid."""

    def __init__(self, token: str, method: str = "sms", detail: str = "Two-factor verification required.") -> None:
        super().__init__(detail)
        self.token = token
        self.method = method
        self.detail = detail


class IQOptionAuthError(PermissionError):
    """Raised when IQ Option authentication or Practice balance resolution fails."""


class _StdlibTlsWebSocket:
    """
    Minimal async RFC-6455 TLS WebSocket fallback using Python stdlib ssl/asyncio
    when the optional `websockets` package is absent in a minimal runtime.
    """

    def __init__(self, reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
        self._reader = reader
        self._writer = writer
        self._closed = False

    @classmethod
    async def connect(cls, url: str, timeout: float = 12.0) -> "_StdlibTlsWebSocket":
        if not url.startswith("wss://"):
            raise ValueError("Only wss:// TLS WebSocket URLs are permitted.")
        rest = url[6:]
        host_port, _, path = rest.partition("/")
        path = "/" + path
        if ":" in host_port:
            host, port_str = host_port.split(":", 1)
            port = int(port_str)
        else:
            host, port = host_port, 443

        ssl_ctx = ssl.create_default_context()
        reader, writer = await asyncio.wait_for(
            asyncio.open_connection(host, port, ssl=ssl_ctx),
            timeout=timeout,
        )
        ws_key = base64.b64encode(os.urandom(16)).decode("ascii")
        handshake = (
            f"GET {path} HTTP/1.1\r\n"
            f"Host: {host}\r\n"
            "Upgrade: websocket\r\n"
            "Connection: Upgrade\r\n"
            f"Sec-WebSocket-Key: {ws_key}\r\n"
            "Sec-WebSocket-Version: 13\r\n"
            "Origin: https://iqoption.com\r\n"
            "User-Agent: Mozilla/5.0\r\n\r\n"
        )
        writer.write(handshake.encode("ascii"))
        await asyncio.wait_for(writer.drain(), timeout=timeout)

        header_bytes = await asyncio.wait_for(reader.readuntil(b"\r\n\r\n"), timeout=timeout)
        header_text = header_bytes.decode("latin1")
        if "101" not in header_text.splitlines()[0]:
            writer.close()
            raise ConnectionError(f"IQ Option WebSocket handshake rejected: {header_text.splitlines()[0]}")

        expected_accept = base64.b64encode(
            hashlib.sha1((ws_key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").encode("ascii")).digest()
        ).decode("ascii")
        if expected_accept not in header_text:
            writer.close()
            raise ConnectionError("IQ Option WebSocket invalid Sec-WebSocket-Accept.")
        return cls(reader, writer)

    async def send(self, text: str) -> None:
        if self._closed:
            raise ConnectionError("WebSocket is closed.")
        payload = text.encode("utf-8")
        mask_key = os.urandom(4)
        length = len(payload)
        header = bytearray([0x81])
        if length < 126:
            header.append(0x80 | length)
        elif length < 65536:
            header.append(0x80 | 126)
            header.extend(struct.pack("!H", length))
        else:
            header.append(0x80 | 127)
            header.extend(struct.pack("!Q", length))
        header.extend(mask_key)
        masked = bytes(payload[i] ^ mask_key[i % 4] for i in range(length))
        self._writer.write(bytes(header) + masked)
        await self._writer.drain()

    async def recv(self) -> str:
        fragments: List[bytes] = []
        while True:
            b1, b2 = await self._reader.readexactly(2)
            fin = (b1 & 0x80) != 0
            opcode = b1 & 0x0F
            masked = (b2 & 0x80) != 0
            length = b2 & 0x7F
            if length == 126:
                length = struct.unpack("!H", await self._reader.readexactly(2))[0]
            elif length == 127:
                length = struct.unpack("!Q", await self._reader.readexactly(8))[0]
            mask = await self._reader.readexactly(4) if masked else b""
            data = await self._reader.readexactly(length) if length > 0 else b""
            if masked:
                data = bytes(data[i] ^ mask[i % 4] for i in range(length))

            if opcode == 0x8:  # close
                self._closed = True
                raise ConnectionError("IQ Option WebSocket closed by server.")
            if opcode == 0x9:  # ping -> pong
                await self._send_control(0xA, data)
                continue
            if opcode == 0xA:  # pong
                continue
            fragments.append(data)
            if fin:
                return b"".join(fragments).decode("utf-8", errors="replace")

    async def _send_control(self, opcode: int, data: bytes) -> None:
        mask_key = os.urandom(4)
        header = bytearray([0x80 | opcode, 0x80 | len(data)])
        header.extend(mask_key)
        masked = bytes(data[i] ^ mask_key[i % 4] for i in range(len(data)))
        self._writer.write(bytes(header) + masked)
        await self._writer.drain()

    async def close(self) -> None:
        if not self._closed:
            self._closed = True
            try:
                self._writer.close()
                await self._writer.wait_closed()
            except Exception:
                pass


def compute_iq_expiration_timestamp(now_epoch_sec: int, expiry_seconds: int) -> Tuple[int, int]:
    """
    Computes IQ Option's aligned `expired` Unix timestamp and `option_type_id`.
    - `option_type_id == 3` for Turbo options (<= 300s): minute-aligned with 30s cutoff.
    - `option_type_id == 1` for Binary options (> 300s): 15-minute (900s) slot-aligned.
    """
    minutes = max(1, (int(expiry_seconds) + 59) // 60)
    option_type_id = 3 if minutes <= 5 else 1
    if option_type_id == 3:
        current_minute = now_epoch_sec - (now_epoch_sec % 60)
        seconds_left = 60 - (now_epoch_sec % 60)
        base_minute = current_minute + (120 if seconds_left < 35 else 60)
        expired = base_minute + (minutes - 1) * 60
        return expired, option_type_id

    slot_step = 900
    binary_expired = ((now_epoch_sec // slot_step) + 1) * slot_step
    min_lead_sec = max(300, minutes * 60 - 120)
    while (binary_expired - now_epoch_sec) < min_lead_sec:
        binary_expired += slot_step
    return binary_expired, option_type_id


def extract_practice_balance(balances: List[Dict[str, Any]]) -> Tuple[int, float, str]:
    """
    Strictly selects ONLY the IQ Option PRACTICE balance (`type == 4`).
    Never selects `type == 1` (REAL money). Raises IQOptionAuthError if absent.
    """
    for item in balances:
        try:
            b_type = int(item.get("type", 0))
        except (TypeError, ValueError):
            continue
        if b_type == 4:
            raw_id = item.get("id")
            if raw_id is None:
                continue
            amount = float(item.get("amount", 0.0) or 0.0)
            currency = str(item.get("currency", "USD") or "USD").upper()
            return int(raw_id), round(amount, 2), currency
    raise IQOptionAuthError("No IQ Option Practice (type=4) balance found on this account. Refusing REAL balance.")


HttpTransportFn = Callable[[str, str, Dict[str, Any], float], Awaitable[Tuple[int, Dict[str, Any], Dict[str, str]]]]
WsFactoryFn = Callable[[str], Awaitable[Any]]


class IQOptionBrokerConnector(BrokerConnector):
    """
    Real IQ Option Broker Adapter locked to the user's PRACTICE (`type == 4`) account.
    Connects via IQ Option HTTP v2 Auth (`auth.iqoption.com/api/v2/login` + `/verify/2fa`)
    and `wss://iqoption.com/echo/websocket` for real candles, real Practice balance sync,
    real Practice option submission (`binary-options.open-option`), and asynchronous settlement
    reconciliation (`socket-option-closed` / `binary-options.get-option`).
    """

    def __init__(
        self,
        email: str = "",
        password: str = "",
        balance_mode: str = "PRACTICE",
        initial_balance: float = 0.0,
        otp_code: str = "",
        two_factor_token: str = "",
        timeout_seconds: float = 12.0,
        http_transport: Optional[HttpTransportFn] = None,
        ws_factory: Optional[WsFactoryFn] = None,
    ) -> None:
        self._email = email.strip()
        self._password = password.strip()
        # Practice lock: never allow unverified REAL switching via Practice connector
        if balance_mode.upper() != "PRACTICE":
            raise PermissionError("IQOptionBrokerConnector is strictly locked to PRACTICE (type=4) mode.")
        self._balance_mode = "PRACTICE"
        self._balance = float(initial_balance)
        self._practice_balance_id: Optional[int] = None
        self._currency = "USD"
        self._otp_code = otp_code.strip()
        self._two_factor_token = two_factor_token.strip()
        self._timeout_seconds = max(3.0, float(timeout_seconds))
        self._http_transport = http_transport
        self._ws_factory = ws_factory

        self._connected = False
        self._ssid = ""
        self._session_id = ""
        self._ws: Any = None
        self._reader_task: Optional[asyncio.Task[None]] = None
        self._pending_requests: Dict[str, asyncio.Future[Dict[str, Any]]] = {}
        self._closed_options: Dict[str, Dict[str, Any]] = {}
        self._latest_candles: Dict[Tuple[int, int], List[Dict[str, float]]] = {}
        self._active_id_cache: Dict[str, int] = dict(PRIMARY_ACTIVE_IDS)
        self._init_snapshot: Optional[Dict[str, Any]] = None
        self._server_offset_ms: int = 0
        self._orders: Dict[str, ConnectorOrderResult] = {}
        self._order_meta: Dict[str, Dict[str, Any]] = {}

    @property
    def name(self) -> str:
        return "IQ Option Practice (Real Account)"

    @property
    def connected(self) -> bool:
        return self._connected

    @property
    def live_authorized(self) -> bool:
        # Strictly locked to Practice (type == 4), never authorizes LIVE real money
        return False

    @property
    def email_masked(self) -> str:
        if not self._email or "@" not in self._email:
            return "practice@local"
        local, domain = self._email.split("@", 1)
        if len(local) <= 2:
            return f"{local[0]}***@{domain}"
        return f"{local[:2]}***@{domain}"

    @property
    def session_id(self) -> str:
        return self._session_id

    @property
    def practice_balance_id(self) -> Optional[int]:
        return self._practice_balance_id

    @property
    def currency(self) -> str:
        return self._currency

    def get_capabilities(self) -> List[str]:
        return [
            "REAL_IQOPTION_PRACTICE",
            "MARKET_CANDLES",
            "DEMO_ORDERS",
            "PAPER_ORDERS",
            "iq_option_practice_account",
            "binary_options",
            "turbo_options",
            "historical_candles",
            "real_time_balance",
            "idempotent_execution",
            "async_settlement_reconcile",
        ]

    def _redact(self, text: str) -> str:
        res = text or ""
        for secret in (self._password, self._ssid, self._otp_code, self._two_factor_token):
            if secret and len(secret) >= 3:
                res = res.replace(secret, "[REDACTED]")
        return res

    async def _http_post(self, url: str, payload: Dict[str, Any]) -> Tuple[int, Dict[str, Any], Dict[str, str]]:
        if self._http_transport is not None:
            return await self._http_transport("POST", url, payload, self._timeout_seconds)
        if httpx is not None:
            async with httpx.AsyncClient(timeout=self._timeout_seconds) as client:
                resp = await client.post(
                    url,
                    json=payload,
                    headers={
                        "Accept": "application/json",
                        "Content-Type": "application/json",
                        "User-Agent": "Mozilla/5.0",
                    },
                )
                try:
                    body = resp.json()
                except Exception:
                    body = {"message": resp.text[:300]}
                headers = {k.lower(): v for k, v in resp.headers.items()}
                return resp.status_code, body, headers

        def _sync_post() -> Tuple[int, Dict[str, Any], Dict[str, str]]:
            data = json.dumps(payload).encode("utf-8")
            req = urllib.request.Request(
                url,
                data=data,
                method="POST",
                headers={
                    "Accept": "application/json",
                    "Content-Type": "application/json",
                    "User-Agent": "Mozilla/5.0",
                },
            )
            try:
                with urllib.request.urlopen(req, timeout=self._timeout_seconds) as resp:
                    raw = resp.read().decode("utf-8", errors="replace")
                    headers = {k.lower(): v for k, v in resp.headers.items()}
                    try:
                        parsed = json.loads(raw)
                    except Exception:
                        parsed = {"message": raw[:300]}
                    return int(resp.status), parsed, headers
            except urllib.error.HTTPError as err:
                raw = err.read().decode("utf-8", errors="replace")
                headers = {k.lower(): v for k, v in err.headers.items()} if err.headers else {}
                try:
                    parsed = json.loads(raw)
                except Exception:
                    parsed = {"message": raw[:300]}
                return int(err.code), parsed, headers

        loop = asyncio.get_running_loop()
        return await loop.run_in_executor(None, _sync_post)

    async def _open_websocket(self) -> Any:
        if self._ws_factory is not None:
            return await self._ws_factory(IQ_WS_URL)
        try:
            import websockets  # type: ignore

            return await websockets.connect(
                IQ_WS_URL,
                open_timeout=self._timeout_seconds,
                ping_interval=20,
                ping_timeout=10,
                origin="https://iqoption.com",
            )
        except ImportError:
            return await _StdlibTlsWebSocket.connect(IQ_WS_URL, timeout=self._timeout_seconds)

    async def connect(self) -> bool:
        if not self._email or "@" not in self._email or "." not in self._email.split("@", 1)[-1]:
            raise ValueError("Invalid email address for IQ Option Practice account.")
        if not self._password and not self._two_factor_token:
            raise ValueError("Password is required for IQ Option Practice sign-in.")

        await self.disconnect()

        # Step 1: HTTP Authentication (or 2FA completion if two_factor_token + otp_code provided)
        ssid = ""
        if self._two_factor_token and self._otp_code:
            status_code, body, headers = await self._http_post(
                IQ_VERIFY_2FA_URL,
                {"token": self._two_factor_token, "code": self._otp_code},
            )
            ssid = self._extract_ssid_from_auth_response(status_code, body, headers)
        else:
            status_code, body, headers = await self._http_post(
                IQ_LOGIN_URL,
                {"identifier": self._email, "password": self._password},
            )
            code_str = str(body.get("code", "")).lower()
            data_obj = body.get("data") if isinstance(body.get("data"), dict) else {}
            if code_str in ("verify", "verify_required", "two_factor") or (
                status_code in (200, 401, 403) and data_obj.get("token") and not data_obj.get("ssid") and not body.get("ssid")
            ):
                tf_token = str(data_obj.get("token") or body.get("token") or "")
                tf_method = str(data_obj.get("method") or "sms")
                if self._otp_code and tf_token:
                    v_status, v_body, v_headers = await self._http_post(
                        IQ_VERIFY_2FA_URL,
                        {"token": tf_token, "code": self._otp_code},
                    )
                    ssid = self._extract_ssid_from_auth_response(v_status, v_body, v_headers)
                else:
                    raise TwoFactorRequiredError(
                        token=tf_token,
                        method=tf_method,
                        detail=f"IQ Option requires {tf_method.upper()} 2FA verification code.",
                    )
            else:
                ssid = self._extract_ssid_from_auth_response(status_code, body, headers)

        if not ssid:
            raise IQOptionAuthError("IQ Option login succeeded without a valid session ssid token.")

        self._ssid = ssid
        self._session_id = f"iq_prac_{uuid.uuid4().hex[:10]}"

        # Step 2: Connect WebSocket and authenticate with ssid
        try:
            self._ws = await self._open_websocket()
            self._reader_task = asyncio.create_task(self._ws_read_loop())
            ssid_resp = await self._send_ws_raw(
                name="ssid",
                msg=self._ssid,
                request_id=f"ssid_{uuid.uuid4().hex[:8]}",
                timeout=self._timeout_seconds,
            )
            if ssid_resp.get("msg") is False:
                raise IQOptionAuthError("IQ Option WebSocket rejected ssid authentication.")

            # Step 3: Fetch balances strictly filtering for type == 4 (PRACTICE)
            balances = await self._fetch_balances()
            bal_id, bal_amount, currency = extract_practice_balance(balances)
            self._practice_balance_id = bal_id
            self._balance = bal_amount
            self._currency = currency
            self._connected = True
            return True
        except Exception:
            await self.disconnect()
            raise

    def _extract_ssid_from_auth_response(
        self,
        status_code: int,
        body: Dict[str, Any],
        headers: Dict[str, str],
    ) -> str:
        data_obj = body.get("data") if isinstance(body.get("data"), dict) else {}
        ssid = str(data_obj.get("ssid") or body.get("ssid") or "").strip()
        if not ssid:
            set_cookie = headers.get("set-cookie", "")
            for part in set_cookie.split(";"):
                kv = part.strip()
                if kv.lower().startswith("ssid="):
                    ssid = kv.split("=", 1)[1].strip()
                    break
        if status_code >= 400 or (str(body.get("code", "")).lower() not in ("", "success") and not ssid):
            msg = str(body.get("message") or data_obj.get("message") or f"HTTP {status_code}")
            raise IQOptionAuthError(self._redact(f"IQ Option login failed: {msg}"))
        return ssid

    async def disconnect(self) -> None:
        self._connected = False
        self._session_id = ""
        self._ssid = ""
        self._practice_balance_id = None
        if self._reader_task is not None:
            self._reader_task.cancel()
            try:
                await self._reader_task
            except BaseException:
                pass
            self._reader_task = None
        for fut in list(self._pending_requests.values()):
            if not fut.done():
                fut.cancel()
        self._pending_requests.clear()
        if self._ws is not None:
            try:
                await self._ws.close()
            except Exception:
                pass
            self._ws = None

    async def _ws_read_loop(self) -> None:
        ws = self._ws
        if ws is None:
            return
        try:
            while True:
                raw = await ws.recv()
                if not raw:
                    continue
                if isinstance(raw, bytes):
                    raw = raw.decode("utf-8", errors="replace")
                try:
                    frame = json.loads(raw)
                except Exception:
                    continue
                if not isinstance(frame, dict):
                    continue

                req_id = frame.get("request_id")
                if req_id and str(req_id) in self._pending_requests:
                    fut = self._pending_requests.pop(str(req_id))
                    if not fut.done():
                        fut.set_result(frame)

                event_name = str(frame.get("name", ""))
                msg = frame.get("msg")
                if event_name == "timeSync":
                    try:
                        raw_t = int(msg or 0)
                        if raw_t > 0:
                            srv_ms = raw_t if raw_t > 10_000_000_000 else raw_t * 1000
                            self._server_offset_ms = srv_ms - int(time.time() * 1000)
                    except (TypeError, ValueError):
                        pass
                elif event_name == "profile" and isinstance(msg, dict):
                    balances = msg.get("balances")
                    if isinstance(balances, list):
                        try:
                            bal_id, bal_amt, cur = extract_practice_balance(balances)
                            self._practice_balance_id = bal_id
                            self._balance = bal_amt
                            self._currency = cur
                        except IQOptionAuthError:
                            pass
                elif event_name in ("socket-option-closed", "option-closed") and isinstance(msg, dict):
                    opt_id = str(msg.get("id") or msg.get("option_id") or "")
                    if opt_id:
                        self._closed_options[opt_id] = msg
                elif event_name == "candle-generated" and isinstance(msg, dict):
                    active_id = int(msg.get("active_id", 0) or 0)
                    size = int(msg.get("size", 60) or 60)
                    if active_id > 0:
                        candle = self._normalize_candle(msg)
                        if candle is not None:
                            series = self._latest_candles.setdefault((active_id, size), [])
                            if series and series[-1]["timestamp"] == candle["timestamp"]:
                                series[-1] = candle
                            else:
                                series.append(candle)
                                if len(series) > 200:
                                    del series[:-200]
        except asyncio.CancelledError:
            return
        except Exception:
            self._connected = False
            for fut in list(self._pending_requests.values()):
                if not fut.done():
                    fut.set_exception(ConnectionError("IQ Option WebSocket disconnected."))
            self._pending_requests.clear()

    async def _send_ws_raw(
        self,
        name: str,
        msg: Any,
        request_id: Optional[str] = None,
        timeout: Optional[float] = None,
    ) -> Dict[str, Any]:
        if self._ws is None:
            raise ConnectionError("IQ Option WebSocket is not open.")
        rid = request_id or f"req_{uuid.uuid4().hex[:10]}"
        loop = asyncio.get_running_loop()
        fut: asyncio.Future[Dict[str, Any]] = loop.create_future()
        self._pending_requests[rid] = fut
        payload = {"name": name, "request_id": rid, "msg": msg}
        await self._ws.send(json.dumps(payload))
        try:
            return await asyncio.wait_for(fut, timeout=timeout or self._timeout_seconds)
        except asyncio.TimeoutError as exc:
            self._pending_requests.pop(rid, None)
            raise TimeoutError(f"IQ Option WebSocket timeout waiting for '{name}'.") from exc

    async def _send_message(
        self,
        msg_name: str,
        body: Dict[str, Any],
        version: str = "1.0",
        timeout: Optional[float] = None,
    ) -> Dict[str, Any]:
        return await self._send_ws_raw(
            name="sendMessage",
            msg={"name": msg_name, "version": version, "body": body},
            timeout=timeout,
        )

    async def _fetch_balances(self) -> List[Dict[str, Any]]:
        try:
            resp = await self._send_message(
                "internal-billing.get-balances",
                {"types_ids": [1, 4], "tournaments_statuses_ids": [3, 2]},
                version="1.0",
            )
            msg = resp.get("msg")
            if isinstance(msg, list):
                return [item for item in msg if isinstance(item, dict)]
        except Exception:
            pass

        prof = await self._send_message("core.get-profile", {}, version="1.0")
        msg = prof.get("msg")
        if isinstance(msg, dict):
            result = msg.get("result") if isinstance(msg.get("result"), dict) else msg
            balances = result.get("balances")
            if isinstance(balances, list):
                return [item for item in balances if isinstance(item, dict)]
        raise IQOptionAuthError("Unable to retrieve IQ Option Practice balances.")

    @staticmethod
    def _normalize_candle(raw: Dict[str, Any]) -> Optional[Dict[str, float]]:
        try:
            ts_raw = int(raw.get("from") or raw.get("timestamp") or 0)
            if ts_raw <= 0:
                return None
            ts_ms = ts_raw if ts_raw > 10_000_000_000 else ts_raw * 1000
            open_p = float(raw.get("open", 0.0))
            close_p = float(raw.get("close", 0.0))
            high_p = float(raw.get("max", raw.get("high", max(open_p, close_p))))
            low_p = float(raw.get("min", raw.get("low", min(open_p, close_p))))
            volume = float(raw.get("volume", 0.0) or 0.0)
            if open_p <= 0 or close_p <= 0 or high_p <= 0 or low_p <= 0:
                return None
            return {
                "timestamp": ts_ms,
                "open": open_p,
                "high": max(high_p, open_p, close_p),
                "low": min(low_p, open_p, close_p),
                "close": close_p,
                "volume": max(0.0, volume),
            }
        except (TypeError, ValueError):
            return None

    async def get_balance(self) -> float:
        if not self._connected:
            return round(self._balance, 2)
        balances = await self._fetch_balances()
        bal_id, bal_amt, cur = extract_practice_balance(balances)
        self._practice_balance_id = bal_id
        self._balance = bal_amt
        self._currency = cur
        return round(self._balance, 2)

    def _server_now_sec(self) -> int:
        return max(1, int(time.time() + (self._server_offset_ms / 1000.0)))

    async def _ensure_init_data(self, force: bool = False) -> Optional[Dict[str, Any]]:
        now = time.time()
        if not force and self._init_snapshot and (now - float(self._init_snapshot.get("fetched_at", 0.0))) < 45.0:
            return self._init_snapshot
        for ver in ("3.0", "1.0"):
            try:
                resp = await self._send_message("get-initialization-data", {}, version=ver, timeout=max(self._timeout_seconds, 12.0))
                msg = resp.get("msg")
                if isinstance(msg, dict) and (msg.get("turbo") or msg.get("binary")):
                    candidates = self._parse_init_candidates(msg, self._server_now_sec())
                    if candidates:
                        self._init_snapshot = {"fetched_at": now, "candidates": candidates}
                        return self._init_snapshot
            except Exception:
                continue
        return self._init_snapshot

    @staticmethod
    def _parse_init_candidates(msg: Dict[str, Any], now_sec: int) -> List[Dict[str, Any]]:
        out: List[Dict[str, Any]] = []
        for bucket_name, opt_type in (("turbo", 3), ("binary", 1)):
            bucket = msg.get(bucket_name)
            if not isinstance(bucket, dict):
                continue
            actives = bucket.get("actives")
            items: List[Tuple[Optional[str], Dict[str, Any]]] = []
            if isinstance(actives, dict):
                items = [(str(k), v) for k, v in actives.items() if isinstance(v, dict)]
            elif isinstance(actives, list):
                items = [(None, v) for v in actives if isinstance(v, dict)]
            for key_str, item in items:
                try:
                    aid = int(item.get("id") or key_str or 0)
                except (TypeError, ValueError):
                    continue
                if aid <= 0:
                    continue
                norm = normalize_iq_ticker(str(item.get("name", "")))
                if not norm:
                    continue
                enabled = bool(item.get("enabled", True))
                suspended = bool(item.get("is_suspended", False))
                sched_ok = is_within_iq_schedule(item.get("schedule"), now_sec)
                comm = (((item.get("option") or {}).get("profit") or {}).get("commission"))
                try:
                    profit_pct = max(25, min(99, int(round(100.0 - float(comm))))) if comm is not None else 85
                except (TypeError, ValueError):
                    profit_pct = 85
                out.append(
                    {
                        "active_id": aid,
                        "ticker": norm,
                        "option_type_id": opt_type,
                        "is_otc": norm.endswith("-OTC"),
                        "tradable": enabled and (not suspended) and sched_ok,
                        "profit_percent": profit_pct,
                    }
                )
        return out

    def _resolve_targets(self, instrument: str, expiry_seconds: int, fallback_profit: int = 85) -> List[Dict[str, Any]]:
        pref_type = 3 if expiry_seconds <= 300 else 1
        alt_type = 1 if pref_type == 3 else 3
        base = normalize_iq_ticker(instrument)
        explicit_otc = base.endswith("-OTC")
        root = base[:-4] if explicit_otc else base
        otc = f"{root}-OTC"

        ordered: List[Dict[str, Any]] = []
        seen: set[Tuple[int, int]] = set()

        def _add(item: Dict[str, Any]) -> None:
            k = (int(item["active_id"]), int(item["option_type_id"]))
            if k not in seen:
                seen.add(k)
                ordered.append(item)

        snap = self._init_snapshot
        if snap and snap.get("candidates"):
            open_list = [c for c in snap["candidates"] if c.get("tradable")]
            if explicit_otc:
                for c in open_list:
                    if c["ticker"] == otc and c["option_type_id"] == pref_type:
                        _add(c)
                for c in open_list:
                    if c["ticker"] == otc and c["option_type_id"] == alt_type:
                        _add(c)
            else:
                for t_type, tick in ((pref_type, root), (pref_type, otc), (alt_type, root), (alt_type, otc)):
                    for c in open_list:
                        if c["ticker"] == tick and c["option_type_id"] == t_type:
                            _add(c)

        if not ordered:
            fallback_ids = (
                [OTC_ACTIVE_IDS.get(instrument, 76)]
                if explicit_otc
                else [self._active_id_cache.get(instrument, PRIMARY_ACTIVE_IDS.get(instrument, 1)), OTC_ACTIVE_IDS.get(instrument, 76)]
            )
            for opt_type in (pref_type, alt_type):
                for aid in fallback_ids:
                    is_otc = aid == OTC_ACTIVE_IDS.get(instrument) and aid != PRIMARY_ACTIVE_IDS.get(instrument)
                    _add(
                        {
                            "active_id": aid,
                            "ticker": otc if is_otc else root,
                            "option_type_id": opt_type,
                            "is_otc": is_otc,
                            "tradable": True,
                            "profit_percent": fallback_profit,
                        }
                    )
        return ordered

    async def get_candles(self, instrument: str, timeframe: str, limit: int = 80) -> List[Dict[str, float]]:
        if not self._connected:
            raise ConnectionError("IQ Option Practice broker is not connected.")
        tf_sec = 60 if timeframe == "1m" else (300 if timeframe == "5m" else 900)
        await self._ensure_init_data(force=False)
        targets = self._resolve_targets(instrument, tf_sec)
        candidates = [int(t["active_id"]) for t in targets] + [
            self._active_id_cache.get(instrument, PRIMARY_ACTIVE_IDS.get(instrument, 1)),
            OTC_ACTIVE_IDS.get(instrument, 76),
        ]
        seen: set[int] = set()
        unique_candidates = [cid for cid in candidates if not (cid in seen or seen.add(cid))]

        now_sec = self._server_now_sec()
        for active_id in unique_candidates:
            resp = await self._send_message(
                "get-candles",
                {
                    "active_id": active_id,
                    "size": tf_sec,
                    "to": now_sec,
                    "count": max(25, min(limit, 500)),
                },
                version="2.0",
            )
            msg = resp.get("msg")
            raw_list = msg.get("candles") if isinstance(msg, dict) else None
            if isinstance(raw_list, list) and len(raw_list) > 0:
                parsed = [c for item in raw_list if isinstance(item, dict) for c in [self._normalize_candle(item)] if c]
                if parsed:
                    parsed.sort(key=lambda c: c["timestamp"])
                    self._active_id_cache[instrument] = active_id
                    self._latest_candles[(active_id, tf_sec)] = parsed[-limit:]
                    return parsed[-limit:]

        raise RuntimeError(f"IQ Option returned no candle history for {instrument} ({timeframe}).")

    async def get_market_data(self, instrument: str) -> Dict[str, float]:
        candles = await self.get_candles(instrument=instrument, timeframe="1m", limit=2)
        latest = candles[-1]
        price = float(latest["close"])
        spec = INSTRUMENT_SPECS.get(instrument, INSTRUMENT_SPECS["EUR/USD"])
        decimals = 2 if float(spec["base"]) >= 100.0 else 5
        half_spread = float(spec["vol"]) * 0.1
        return {
            "bid": round(price - half_spread, decimals),
            "ask": round(price + half_spread, decimals),
            "price": round(price, decimals),
            "timestamp": float(latest["timestamp"]),
        }

    async def submit_order(
        self,
        instrument: str,
        timeframe: str,
        direction: str,
        amount: float,
        expiry_seconds: int,
        correlation_id: Optional[str] = None,
    ) -> ConnectorOrderResult:
        if not self._connected or self._practice_balance_id is None:
            raise ConnectionError("IQ Option Practice account is not connected.")

        current_bal = await self.get_balance()
        if amount > current_bal:
            raise ValueError(
                f"Insufficient IQ Option Practice balance (${current_bal:,.2f}) for stake ${amount:,.2f}."
            )

        await self._ensure_init_data(force=False)
        spec = INSTRUMENT_SPECS.get(instrument, INSTRUMENT_SPECS["EUR/USD"])
        default_profit = int(round(float(spec["payout"]) * 100))
        targets = self._resolve_targets(instrument, expiry_seconds, default_profit)

        corr = correlation_id or f"corr_{uuid.uuid4().hex[:10]}"
        latest_price = 0.0
        first_aid = int(targets[0]["active_id"]) if targets else PRIMARY_ACTIVE_IDS.get(instrument, 1)
        cached = self._latest_candles.get((first_aid, 60))
        if cached:
            latest_price = float(cached[-1]["close"])
        else:
            try:
                latest_price = float((await self.get_market_data(instrument))["price"])
            except Exception:
                latest_price = 0.0

        tried: set[Tuple[int, int, int]] = set()
        refreshed_once = False
        last_err_detail = "Broker rejected Practice order."
        idx = 0
        option_id: Any = None
        msg_dict: Dict[str, Any] = {}
        expired = self._server_now_sec() + max(60, expiry_seconds)
        while idx < len(targets):
            target = targets[idx]
            idx += 1
            aid = int(target["active_id"])
            opt_pref = int(target["option_type_id"])
            profit_percent = int(target.get("profit_percent") or default_profit)
            if (aid, opt_pref, profit_percent) in tried:
                continue
            tried.add((aid, opt_pref, profit_percent))

            eff_expiry = max(expiry_seconds, 360) if opt_pref == 1 else min(max(expiry_seconds, 60), 300)
            now_sec = self._server_now_sec()
            expired, option_type_id = compute_iq_expiration_timestamp(now_sec, eff_expiry)

            resp = await self._send_message(
                "binary-options.open-option",
                {
                    "user_balance_id": self._practice_balance_id,
                    "active_id": aid,
                    "option_type_id": option_type_id,
                    "direction": direction.lower(),
                    "expired": expired,
                    "price": round(float(amount), 2),
                    "profit_percent": profit_percent,
                },
                version="1.0",
            )

            status_code = int(resp.get("status", 0) or 0)
            msg = resp.get("msg")
            msg_dict = msg if isinstance(msg, dict) else {}
            option_id = msg_dict.get("id") or msg_dict.get("option_id")
            if not (status_code and status_code >= 4000) and option_id is not None:
                self._active_id_cache[instrument] = aid
                break

            last_err_detail = str(
                msg_dict.get("message")
                or msg_dict.get("reason")
                or msg_dict.get("error")
                or msg
                or "Broker rejected Practice order."
            )
            lower_err = last_err_detail.lower()
            is_terminal_account_err = any(
                k in lower_err
                for k in (
                    "insufficient",
                    "not enough",
                    "balance",
                    "unauthorized",
                    "forbidden",
                    "blocked",
                    "minimum amount",
                    "min amount",
                    "maximum amount",
                    "max amount",
                )
            )
            option_id = None
            if is_terminal_account_err:
                break
            if not refreshed_once:
                refreshed_once = True
                await self._ensure_init_data(force=True)
                targets = targets + self._resolve_targets(instrument, expiry_seconds, default_profit)

        if option_id is None:
            order_id = f"iq_rej_{uuid.uuid4().hex[:10]}"
            result = ConnectorOrderResult(
                order_id=order_id,
                status="REJECTED",
                entry_price=latest_price,
                exit_price=0.0,
                pnl=0.0,
                message=self._redact(last_err_detail),
                lifecycle_state="REJECTED",
                settlement_outcome=None,
                broker_order_id=None,
                correlation_id=corr,
            )
            self._orders[order_id] = result
            return result

        broker_id = str(option_id)
        entry_price = float(msg_dict.get("value") or msg_dict.get("price_open") or latest_price or 0.0)
        order_id = f"iq_ord_{broker_id}"
        result = ConnectorOrderResult(
            order_id=order_id,
            status="PENDING",
            entry_price=entry_price,
            exit_price=0.0,
            pnl=0.0,
            message=f"IQ Option Practice order #{broker_id} open (expires at {expired}).",
            lifecycle_state="PENDING",
            settlement_outcome=None,
            broker_order_id=broker_id,
            correlation_id=corr,
        )
        self._orders[order_id] = result
        self._orders[broker_id] = result
        self._order_meta[broker_id] = {"amount": float(amount), "expired": expired}
        # Refresh Practice balance immediately after order placement
        try:
            await self.get_balance()
        except Exception:
            pass
        return result

    async def get_order_status(self, order_id: str) -> ConnectorOrderResult:
        return await self.reconcile_order(order_id)

    async def get_settlement_result(self, order_id: str) -> ConnectorOrderResult:
        return await self.reconcile_order(order_id)

    async def reconcile_order(
        self,
        order_id: str,
        correlation_id: Optional[str] = None,
    ) -> ConnectorOrderResult:
        existing = self._orders.get(order_id)
        broker_id = (existing.broker_order_id if existing else None) or order_id.replace("iq_ord_", "")
        meta = self._order_meta.get(broker_id, {})
        stake = float(meta.get("amount", 0.0))

        closed_msg = self._closed_options.get(broker_id)
        if closed_msg is None and self._connected:
            lookup_val: Any = int(broker_id) if broker_id.isdigit() else broker_id
            resp = await self._send_message("binary-options.get-option", {"option_id": lookup_val}, version="1.0")
            msg = resp.get("msg")
            if isinstance(msg, dict):
                result_obj = msg.get("result") if isinstance(msg.get("result"), dict) else msg
                if result_obj.get("is_closed") or str(result_obj.get("win", "")).lower() in ("win", "loose", "loss", "equal"):
                    closed_msg = result_obj

        if closed_msg is None:
            if existing is None:
                raise KeyError(f"Order {order_id} not found on IQ Option Practice session.")
            return existing

        win_flag = str(closed_msg.get("win", "")).lower()
        win_amount = float(closed_msg.get("win_amount", 0.0) or 0.0)
        invested = float(closed_msg.get("amount", stake) or stake)
        entry_p = float(closed_msg.get("value", existing.entry_price if existing else 0.0) or 0.0)
        exit_p = float(closed_msg.get("close_value", closed_msg.get("exp_value", entry_p)) or entry_p)

        if win_flag == "win":
            outcome = "WON"
            pnl = round(win_amount - invested, 2) if win_amount > 0 else round(invested * 0.85, 2)
        elif win_flag == "equal":
            outcome = "WON"
            pnl = 0.0
        else:
            outcome = "LOST"
            pnl = round(-invested, 2)

        try:
            await self.get_balance()
        except Exception:
            pass

        settled = ConnectorOrderResult(
            order_id=existing.order_id if existing else f"iq_ord_{broker_id}",
            status=outcome,
            entry_price=entry_p,
            exit_price=exit_p,
            pnl=pnl,
            message=f"IQ Option Practice order #{broker_id} settled ({outcome}, PnL ${pnl:+.2f}).",
            lifecycle_state="SETTLED",
            settlement_outcome=outcome,
            broker_order_id=broker_id,
            correlation_id=correlation_id or (existing.correlation_id if existing else broker_id),
        )
        self._orders[settled.order_id] = settled
        self._orders[broker_id] = settled
        return settled
