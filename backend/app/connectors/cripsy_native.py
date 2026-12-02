from __future__ import annotations

import asyncio
import math
from typing import Any, Dict, List, Optional

from app.connectors.base import BrokerConnector, ConnectorOrderResult
from app.connectors.history_schema import profile_history_payload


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
        # Local order metadata is retained only for this connected process.
        # If it is lost on restart, reconciliation must fail closed.
        self._orders: Dict[str, Dict[str, Any]] = {}

    @property
    def name(self) -> str:
        return "Cripsy Native IQ Option Practice"

    @property
    def connected(self) -> bool:
        return self._connected

    @property
    def live_authorized(self) -> bool:
        return False

    def get_capabilities(self) -> List[str]:
        if not self._connected:
            return []
        return [
            "CRIPSY_NATIVE", "PRACTICE_SESSION", "MARKET_CANDLES", "REAL_TIME_BALANCE",
            "DEMO_ORDERS",
        ]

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

    async def get_closed_position_history(
        self, limit: int = 50, offset: int = 0, instrument: Optional[str] = None,
    ) -> Dict[str, Any]:
        """Read documented Cripsy Practice history; preserve raw fields without guessing."""
        await self.get_balance_snapshot()
        if not 1 <= int(limit) <= 100:
            raise ValueError("History limit must be between 1 and 100.")
        if int(offset) < 0 or int(offset) > 10000:
            raise ValueError("History offset must be between 0 and 10000.")
        if instrument is not None and (
            not instrument.strip() or len(instrument) > 20
            or not all(ch.isalnum() or ch in "-_./" for ch in instrument)
        ):
            raise ValueError("Invalid instrument for broker history query.")
        client = self._require_client()
        history_method = getattr(client, "history", None)
        if not callable(history_method):
            return {"connector": "CRIPSY_NATIVE", "account_type": "PRACTICE",
                    "history_supported": False, "reason": "CLIENT_HISTORY_METHOD_UNAVAILABLE",
                    "records": None, "read_only": True}
        # Cripsy 0.3.1 accepts a symbol argument, but its implementation only
        # checks whether the fetched page contains a matching symbol. It does
        # not filter the returned positions. Passing an instrument here would
        # mislabel mixed-symbol pages and corrupt pagination audits/checkpoints.
        # Fail closed until upstream filtering is implemented and verified.
        if instrument is not None:
            return {
                "connector": "CRIPSY_NATIVE",
                "account_type": "PRACTICE",
                "history_supported": False,
                "history_method_available": True,
                "instrument_filter_supported": False,
                "requested_instrument": instrument,
                "reason": "INSTRUMENT_FILTER_NOT_SUPPORTED_BY_CRIPSY_0_3_1",
                "records": None,
                "read_only": True,
            }
        raw = await asyncio.to_thread(history_method, int(limit), int(offset), None)
        page_metadata: Dict[str, Any] = {}
        if isinstance(raw, dict):
            # Cripsy 0.3.1 returns PositionHistory as
            # {"positions": [...], "offset": n, "total": n|None}.
            # Persist/profile the actual position rows, not the envelope as a
            # single fake record, while retaining the broker pagination facts.
            positions = raw.get("positions")
            if not isinstance(positions, list):
                raise ValueError("Cripsy returned a history object without a positions array.")
            records = positions
            page_metadata = {
                "broker_offset": raw.get("offset"),
                "broker_total": raw.get("total"),
            }
        elif isinstance(raw, list):
            # Retain compatibility with bindings/fakes that expose bare rows.
            records = raw
        else:
            raise ValueError("Cripsy returned an unsupported history payload type.")
        return {"connector": "CRIPSY_NATIVE", "account_type": "PRACTICE",
                "history_supported": True, "limit": int(limit), "offset": int(offset),
                "instrument": None, "records": records, "page_metadata": page_metadata,
                "schema_profile": profile_history_payload(records),
                "schema_verified": False, "expiry_confirmation_available": False,
                "read_only": True}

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
        # Phase C1 deliberately enables classic CALL/PUT only. Digital and Blitz
        # remain unavailable until their separate request contracts are verified.
        if direction.upper() not in {"CALL", "PUT"}:
            raise ValueError("Cripsy Practice supports only CALL or PUT directions.")
        if not math.isfinite(float(amount)) or float(amount) <= 0:
            raise ValueError("Order amount must be a finite positive number.")
        if expiry_seconds < 60 or expiry_seconds > 3600 or expiry_seconds % 60:
            raise ValueError("Classic Cripsy expiry must be a whole number of minutes between 1 and 60.")

        snapshot = await self.get_balance_snapshot()
        if float(amount) > float(snapshot["balance"]):
            raise ValueError("Order amount exceeds the verified available Practice balance.")
        client = self._require_client()
        assets = await self.get_assets()
        asset = next((item for item in assets if item["symbol"] == instrument), None)
        if asset is None:
            raise ValueError("Instrument is not present in the native Cripsy asset catalog.")
        if asset["status"] != "Open":
            raise PermissionError("Broker market is not Open for this instrument.")

        payout = await self.get_payout(instrument, expiry_seconds)
        if payout.get("symbol") != instrument or payout.get("expiration_seconds") != expiry_seconds:
            raise ValueError("Broker payout does not match the requested instrument and expiry.")

        candles = await self.get_candles(instrument, "1m", 25)
        entry_price = self._finite_number(candles[-1]["close"], "entry_price")
        # The catalog can be stale. Recheck the live broker market status just
        # before submission so a market closure/suspension cannot pass on cache.
        market_status = await self.get_asset_status(instrument)
        if market_status != "Open":
            raise PermissionError(
                f"Broker market status is {market_status}; order submission blocked."
            )

        # Revalidate account type and available balance immediately before the
        # irreversible broker call.
        snapshot = await self.get_balance_snapshot()
        if snapshot["account_type"] != "PRACTICE":
            raise PermissionError("Active account is not confirmed as Practice; order blocked.")
        if float(amount) > float(snapshot["balance"]):
            raise ValueError("Order amount exceeds the latest verified available Practice balance.")

        try:
            broker_order_id = await asyncio.to_thread(
                client.buy, instrument, float(amount), direction.lower(), expiry_seconds // 60
            )
        except (TimeoutError, ConnectionError):
            # Never retry an ambiguous submission: the broker may have accepted it.
            raise
        if not broker_order_id:
            raise RuntimeError("Cripsy did not return a broker order ID.")
        order_id = str(broker_order_id)
        self._orders[order_id] = {
            "instrument": instrument,
            "amount": float(amount),
            "direction": direction.upper(),
            "expiry_seconds": int(expiry_seconds),
            "entry_price": entry_price,
            "payout_percent": float(payout["profit_percent"]),
            "balance_id": int(snapshot["balance_id"]),
            "correlation_id": correlation_id,
        }
        return ConnectorOrderResult(
            order_id=order_id,
            broker_order_id=order_id,
            status="PENDING",
            lifecycle_state="PENDING",
            entry_price=entry_price,
            message="Cripsy acknowledged Practice order; awaiting broker settlement event.",
            correlation_id=correlation_id,
            payout_percent=float(payout["profit_percent"]),
        )

    async def _read_order_outcome(self, order_id: str) -> str:
        client = self._require_client()
        await self.get_balance_snapshot()
        # Cripsy result() only reads the event-fed local cache. It does not
        # wait for IQ Option to publish OrderClosed, so polling it alone can
        # leave settled orders stuck at Pending indefinitely. wait_result()
        # subscribes to the broker event stream for this order, then falls
        # back to the same cache when its bounded wait expires.
        raw = await asyncio.to_thread(client.wait_result, order_id, 0.25)
        raw_value = str(raw).strip().lower()
        # Strip any enum namespace and payload before classifying the outcome.
        # For example: "Result.Win(0.87)" -> "win". Splitting the whole
        # string on "." would incorrectly turn Win(0.87) into "87)".
        value = raw_value.split("(", 1)[0].rsplit(".", 1)[-1].rsplit("::", 1)[-1].strip()
        if value in {"pending", "none", ""}:
            return "PENDING"
        if value in {"win", "won"}:
            return "WON"
        if value in {"loss", "lost", "loose"}:
            return "LOST"
        if value in {"equal", "draw"}:
            # Current ledger does not model refunded/equal outcomes distinctly.
            return "UNKNOWN"
        return "UNKNOWN"

    def restore_order_metadata(
        self, order_id: str, *, instrument: str, amount: float, direction: str,
        expiry_seconds: int, entry_price: float, payout_percent: float,
        correlation_id: Optional[str] = None,
    ) -> None:
        """Restore settlement inputs from the durable SQLite order ledger."""
        amount_value = self._finite_number(amount, "restored order amount")
        entry_value = self._finite_number(entry_price, "restored entry price")
        payout_value = self._finite_number(payout_percent, "restored payout percent")
        if amount_value <= 0 or entry_value <= 0 or not 0 <= payout_value <= 100:
            raise ValueError("Persisted Cripsy order metadata is invalid; settlement remains UNKNOWN.")
        if direction.upper() not in {"CALL", "PUT"}:
            raise ValueError("Persisted Cripsy order direction is invalid; settlement remains UNKNOWN.")
        if expiry_seconds < 60 or expiry_seconds > 3600 or expiry_seconds % 60:
            raise ValueError("Persisted Cripsy order expiry is invalid; settlement remains UNKNOWN.")
        self._orders[str(order_id)] = {
            "instrument": instrument,
            "amount": amount_value,
            "direction": direction.upper(),
            "expiry_seconds": int(expiry_seconds),
            "entry_price": entry_value,
            "payout_percent": payout_value,
            "balance_id": None,
            "correlation_id": correlation_id,
        }

    async def get_order_status(self, order_id: str) -> ConnectorOrderResult:
        outcome = await self._read_order_outcome(order_id)
        meta = self._orders.get(str(order_id))
        if outcome == "PENDING":
            return ConnectorOrderResult(
                order_id=str(order_id), broker_order_id=str(order_id),
                status="PENDING", lifecycle_state="PENDING",
                entry_price=float(meta["entry_price"]) if meta else 0.0,
                message="Broker reports order is still pending.",
            )
        if outcome == "UNKNOWN" or meta is None:
            return ConnectorOrderResult(
                order_id=str(order_id), broker_order_id=str(order_id),
                status="UNKNOWN", lifecycle_state="UNKNOWN",
                message="Broker outcome or local order metadata is unavailable; manual reconciliation required.",
            )
        return await self.get_settlement_result(order_id)

    async def get_settlement_result(self, order_id: str) -> ConnectorOrderResult:
        outcome = await self._read_order_outcome(order_id)
        meta = self._orders.get(str(order_id))
        if outcome == "PENDING":
            return ConnectorOrderResult(
                order_id=str(order_id), broker_order_id=str(order_id),
                status="PENDING", lifecycle_state="PENDING",
                entry_price=float(meta["entry_price"]) if meta else 0.0,
                message="Broker settlement is pending.",
            )
        if outcome == "UNKNOWN" or meta is None:
            return ConnectorOrderResult(
                order_id=str(order_id), broker_order_id=str(order_id),
                status="UNKNOWN", lifecycle_state="UNKNOWN",
                message="Cannot verify settlement from native result cache and retained order metadata.",
            )

        amount = float(meta["amount"])
        payout_fraction = float(meta["payout_percent"]) / 100.0
        if outcome == "WON":
            pnl = round(amount * payout_fraction, 2)
        elif outcome == "LOST":
            pnl = round(-amount, 2)
        else:
            pnl = 0.0
        # The Python binding exposes outcome but not a guaranteed close price.
        # Do not fabricate an exit price.
        return ConnectorOrderResult(
            order_id=str(order_id), broker_order_id=str(order_id),
            status=outcome, lifecycle_state="SETTLED",
            settlement_outcome=outcome, entry_price=float(meta["entry_price"]),
            exit_price=0.0, pnl=pnl,
            message=f"Cripsy Practice broker settlement: {outcome}; PnL derived from broker payout and stake.",
            correlation_id=meta.get("correlation_id"),
        )

    async def reconcile_order(self, order_id: str, correlation_id: Optional[str] = None) -> ConnectorOrderResult:
        result = await self.get_order_status(order_id)
        if correlation_id and result.correlation_id is None:
            return ConnectorOrderResult(
                order_id=result.order_id, broker_order_id=result.broker_order_id,
                status=result.status, lifecycle_state=result.lifecycle_state,
                entry_price=result.entry_price, exit_price=result.exit_price,
                pnl=result.pnl, message=result.message, settlement_outcome=result.settlement_outcome,
                correlation_id=correlation_id,
            )
        return result
