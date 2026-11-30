from __future__ import annotations

import asyncio
import math
from typing import Any, Dict, List, Optional

from app.connectors.base import BrokerConnector, ConnectorOrderResult


class CripsyPracticeConnector(BrokerConnector):
    """Read-only Phase A adapter for the native Cripsy Python binding.

    This adapter deliberately exposes no order capability. It refuses to start
    unless both the native session and active balance explicitly identify a
    Practice account. No fallback balance or synthetic market data is used.
    """

    _INTERVALS = {"1m": 60, "5m": 300, "15m": 900}

    def __init__(self, email: str, password: str, timeout_seconds: float = 15.0) -> None:
        self._email = email.strip()
        self._password = password
        self._timeout = max(3.0, float(timeout_seconds))
        self._client: Any = None
        self._connected = False
        self._balance = 0.0
        self._currency = "USD"
        self._balance_id: Optional[int] = None

    @property
    def name(self) -> str:
        return "Cripsy Native IQ Option Practice (read-only)"

    @property
    def connected(self) -> bool:
        return self._connected

    @property
    def live_authorized(self) -> bool:
        return False

    def get_capabilities(self) -> List[str]:
        if not self._connected:
            return []
        return ["CRIPSY_NATIVE", "PRACTICE_SESSION", "MARKET_CANDLES", "REAL_TIME_BALANCE"]

    @staticmethod
    def _account_type(value: Any) -> str:
        if isinstance(value, dict):
            value = value.get("account_type", value.get("type", ""))
        return str(value).strip().lower().split(".")[-1]

    @staticmethod
    def _finite_number(value: Any, field: str) -> float:
        number = float(value)
        if not math.isfinite(number):
            raise ValueError(f"Cripsy returned non-finite {field}.")
        return number

    async def connect(self) -> bool:
        if self._connected:
            return True
        if not self._email or not self._password:
            raise ValueError("IQ Option credentials are required for Cripsy Practice login.")
        client = None
        try:
            from cripsy_binary_api import Client

            connect_task = asyncio.create_task(
                asyncio.to_thread(Client.connect_iqoption, self._email, self._password, practice=True)
            )
            try:
                # shield() prevents wait_for from cancelling the asyncio wrapper;
                # the native blocking call keeps running in its worker thread.
                client = await asyncio.wait_for(asyncio.shield(connect_task), timeout=self._timeout)
            except asyncio.TimeoutError as exc:
                async def close_late_client() -> None:
                    try:
                        late_client = await connect_task
                        await asyncio.to_thread(late_client.close)
                    except Exception:
                        pass

                # The native call cannot be force-stopped safely. Close its
                # Client as soon as it returns so a timeout cannot leak a socket.
                asyncio.create_task(close_late_client())
                raise TimeoutError("Cripsy Practice login exceeded the configured timeout.") from exc
            is_connected = await asyncio.to_thread(client.is_connected)
            if not is_connected:
                raise ConnectionError("Cripsy reports that the IQ Option session is disconnected.")

            session = await asyncio.to_thread(client.session)
            balance = await asyncio.to_thread(client.balance)
            if not isinstance(session, dict) or not isinstance(balance, dict):
                raise RuntimeError("Cripsy returned an invalid session/balance payload.")
            if self._account_type(session) != "practice":
                raise PermissionError("Cripsy session is not explicitly Practice; refusing connection.")
            if self._account_type(balance) != "practice":
                raise PermissionError("Cripsy active balance is not explicitly Practice; refusing connection.")

            amount = self._finite_number(balance.get("amount"), "balance")
            balance_id = int(balance.get("balance_id", balance.get("id")))
            currency = str(balance.get("currency", "USD")).upper()
            if amount < 0 or balance_id <= 0 or not currency:
                raise ValueError("Cripsy returned invalid Practice balance metadata.")

            self._client = client
            self._balance = amount
            self._balance_id = balance_id
            self._currency = currency
            self._connected = True
            return True
        except BaseException:
            if client is not None:
                try:
                    await asyncio.to_thread(client.close)
                except Exception:
                    pass
            raise

    async def disconnect(self) -> None:
        client, self._client = self._client, None
        self._connected = False
        self._balance_id = None
        if client is not None:
            await asyncio.to_thread(client.close)

    def _require_client(self) -> Any:
        if not self._connected or self._client is None:
            raise ConnectionError("Cripsy Practice session is not connected.")
        return self._client

    async def get_assets(self) -> List[Dict[str, Any]]:
        await self.get_balance_snapshot()
        client = self._require_client()
        raw = await asyncio.to_thread(client.assets)
        if not isinstance(raw, list):
            raise ValueError("Cripsy returned an invalid asset catalog.")
        assets: List[Dict[str, Any]] = []
        for item in raw:
            if not isinstance(item, dict):
                raise ValueError("Cripsy returned a malformed asset entry.")
            symbol = str(item.get("symbol", "")).strip()
            name = str(item.get("name", "")).strip()
            status = str(item.get("status", "")).split(".")[-1]
            if not symbol or not name or status not in {"Open", "Closed", "Suspended"}:
                continue
            payout = item.get("payout_percent")
            if payout is not None:
                payout = self._finite_number(payout, "asset.payout_percent")
                if not 0.0 <= payout <= 100.0:
                    raise ValueError("Cripsy returned an invalid asset payout.")
            assets.append({
                "symbol": symbol,
                "name": name,
                "class": str(item.get("class", "")).split(".")[-1],
                "opcode": int(item.get("opcode", 0)),
                "status": status,
                "payout_percent": payout,
                "sector": item.get("sector"),
                "schedule": item.get("schedule"),
                "extras": item.get("extras"),
            })
        return assets

    async def get_asset_status(self, instrument: str) -> str:
        await self.get_balance_snapshot()
        client = self._require_client()
        status_value = await asyncio.to_thread(client.asset_status, instrument)
        status_text = str(status_value).split(".")[-1]
        if status_text not in {"Open", "Closed", "Suspended"}:
            raise ValueError("Cripsy returned an unknown market status.")
        return status_text

    async def get_payout(self, instrument: str, expiration_seconds: int) -> Dict[str, Any]:
        await self.get_balance_snapshot()
        client = self._require_client()
        if not 1 <= int(expiration_seconds) <= 86400:
            raise ValueError("Payout expiration must be between 1 and 86400 seconds.")
        raw = await asyncio.to_thread(client.payout, instrument, int(expiration_seconds))
        if not isinstance(raw, dict):
            raise ValueError("Cripsy returned an invalid payout payload.")
        symbol = str(raw.get("symbol", "")).strip()
        seconds = int(raw.get("expiration_seconds", 0))
        profit = self._finite_number(raw.get("profit_percent"), "payout.profit_percent")
        if symbol != instrument or seconds != int(expiration_seconds) or not 0.0 <= profit <= 100.0:
            raise ValueError("Cripsy returned inconsistent payout metadata.")
        return {
            "symbol": symbol,
            "expiration_seconds": seconds,
            "profit_percent": profit,
            "is_spot": bool(raw.get("is_spot", False)),
            "strike": raw.get("strike"),
            "closed": bool(raw.get("closed", False)),
        }

    async def get_ticks(self, instrument: str, seconds: float = 2.0) -> List[Dict[str, Any]]:
        await self.get_balance_snapshot()
        client = self._require_client()
        duration = float(seconds)
        if not math.isfinite(duration) or not 0.1 <= duration <= 5.0:
            raise ValueError("Tick capture duration must be between 0.1 and 5 seconds.")
        raw = await asyncio.to_thread(client.ticks, instrument, seconds=duration)
        if not isinstance(raw, list):
            raise ValueError("Cripsy returned an invalid tick stream payload.")
        ticks: List[Dict[str, Any]] = []
        for item in raw:
            if not isinstance(item, dict):
                raise ValueError("Cripsy returned a malformed tick.")
            price = self._finite_number(item.get("price"), "tick.price")
            at_ms = int(item.get("at_ms", 0))
            bid = item.get("bid")
            ask = item.get("ask")
            bid = self._finite_number(bid, "tick.bid") if bid is not None else None
            ask = self._finite_number(ask, "tick.ask") if ask is not None else None
            if price <= 0 or at_ms <= 0 or (bid is not None and bid <= 0) or (ask is not None and ask <= 0):
                raise ValueError("Cripsy returned invalid tick values.")
            ticks.append({"price": price, "bid": bid, "ask": ask, "at_ms": at_ms})
        return ticks

    async def get_market_data(self, instrument: str) -> Dict[str, float]:
        # Cripsy exposes ticks, but the published Python surface does not
        # document a bid/ask quote contract. Do not fabricate a spread by
        # copying the last candle close into both fields.
        raise NotImplementedError(
            "Cripsy Phase A does not expose verified bid/ask market data; use get_candles()."
        )

    async def get_candles(self, instrument: str, timeframe: str, limit: int = 80) -> List[Dict[str, float]]:
        await self.get_balance_snapshot()
        client = self._require_client()
        if timeframe not in self._INTERVALS:
            raise ValueError(f"Unsupported timeframe: {timeframe}")
        if not 25 <= int(limit) <= 500:
            raise ValueError("Candle limit must be between 25 and 500.")
        raw = await asyncio.to_thread(
            client.candles, instrument, interval=self._INTERVALS[timeframe], count=int(limit)
        )
        candles: List[Dict[str, float]] = []
        for item in raw:
            row = {
                "timestamp": float(int(item["from"]) * 1000),
                "open": self._finite_number(item["open"], "candle.open"),
                "high": self._finite_number(item["high"], "candle.high"),
                "low": self._finite_number(item["low"], "candle.low"),
                "close": self._finite_number(item["close"], "candle.close"),
                "volume": self._finite_number(item.get("volume") or 0.0, "candle.volume"),
            }
            if row["low"] > min(row["open"], row["close"]) or row["high"] < max(row["open"], row["close"]) or row["high"] < row["low"]:
                raise ValueError("Cripsy returned an invalid OHLC candle.")
            candles.append(row)
        if len(candles) < 25:
            raise RuntimeError(f"Cripsy returned only {len(candles)} candles; at least 25 are required.")
        return candles

    async def get_balance_snapshot(self) -> Dict[str, Any]:
        client = self._require_client()
        is_connected = await asyncio.to_thread(client.is_connected)
        if not is_connected:
            self._connected = False
            raise ConnectionError("Cripsy Practice session is disconnected.")
        session = await asyncio.to_thread(client.session)
        balance = await asyncio.to_thread(client.balance)
        if not isinstance(session, dict) or self._account_type(session) != "practice":
            self._connected = False
            raise PermissionError("Cripsy session is no longer confirmed as Practice.")
        if not isinstance(balance, dict) or self._account_type(balance) != "practice":
            self._connected = False
            raise PermissionError("Active Cripsy balance is no longer confirmed as Practice.")
        amount = self._finite_number(balance.get("amount"), "balance")
        balance_id = int(balance.get("balance_id", balance.get("id")))
        currency = str(balance.get("currency", "USD")).upper()
        if amount < 0 or balance_id <= 0 or not currency:
            raise ValueError("Cripsy returned invalid Practice balance metadata.")
        self._balance = amount
        self._balance_id = balance_id
        self._currency = currency
        return {
            "connected": True,
            "account_type": "PRACTICE",
            "balance": round(amount, 2),
            "currency": currency,
            "balance_id": balance_id,
            "source": "CRIPSY_NATIVE",
        }

    async def get_balance(self) -> float:
        snapshot = await self.get_balance_snapshot()
        return snapshot["balance"]

    async def submit_order(self, instrument: str, timeframe: str, direction: str, amount: float,
                           expiry_seconds: int, correlation_id: Optional[str] = None) -> ConnectorOrderResult:
        raise PermissionError("Cripsy Phase A is read-only. Practice order execution is not enabled yet.")

    async def get_order_status(self, order_id: str) -> ConnectorOrderResult:
        raise NotImplementedError("Order status is unavailable in read-only Phase A.")

    async def get_settlement_result(self, order_id: str) -> ConnectorOrderResult:
        raise NotImplementedError("Settlement is unavailable in read-only Phase A.")

    async def reconcile_order(self, order_id: str, correlation_id: Optional[str] = None) -> ConnectorOrderResult:
        raise NotImplementedError("Reconciliation is unavailable in read-only Phase A.")
