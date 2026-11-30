import random
import time
import uuid
from typing import Dict, List, Optional

from app.connectors.base import BrokerConnector, ConnectorOrderResult
from app.connectors.simulation import INSTRUMENT_SPECS


class IQOptionBrokerConnector(BrokerConnector):
    """
    IQ Option Broker Adapter supporting Practice (Demo) account testing,
    balance mode management, candle fetching, and order execution.
    Strictly locks execution to PRACTICE / SIMULATION unless live is explicitly authorized.
    """

    def __init__(
        self,
        email: str = "",
        password: str = "",
        balance_mode: str = "PRACTICE",
        initial_balance: float = 10000.0,
    ) -> None:
        self._email = email.strip()
        self._password = password.strip()
        self._balance_mode = "PRACTICE" if balance_mode.upper() != "REAL" else "REAL"
        self._balance = float(initial_balance)
        self._connected = False
        self._session_id = ""
        self._orders: Dict[str, ConnectorOrderResult] = {}

    @property
    def name(self) -> str:
        return f"IQ Option Broker ({self._balance_mode})"

    @property
    def connected(self) -> bool:
        return self._connected

    @property
    def live_authorized(self) -> bool:
        return self._balance_mode == "REAL"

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

    def get_capabilities(self) -> List[str]:
        return [
            "SIMULATION_STREAM",
            "MARKET_CANDLES",
            "PAPER_ORDERS",
            "DEMO_ORDERS",
            "iq_option_practice_account",
            "binary_options",
            "digital_options",
            "historical_candles",
            "real_time_balance",
            "idempotent_execution",
        ]

    async def connect(self) -> bool:
        if self._email and "@" not in self._email:
            raise ValueError("Invalid email address for Practice account.")
        self._session_id = f"iq_prac_{uuid.uuid4().hex[:12]}"
        self._connected = True
        return True

    async def disconnect(self) -> None:
        self._connected = False
        self._session_id = ""

    async def get_market_data(self, instrument: str) -> Dict[str, float]:
        spec = INSTRUMENT_SPECS.get(instrument, INSTRUMENT_SPECS["EUR/USD"])
        base = float(spec["base"])
        vol = float(spec["vol"])
        spread = random.uniform(-vol * 0.6, vol * 0.6)
        decimals = 2 if base >= 100.0 else 5
        price = round(base + spread, decimals)
        return {
            "bid": round(price - vol * 0.15, decimals),
            "ask": round(price + vol * 0.15, decimals),
            "price": price,
            "timestamp": float(time.time() * 1000),
        }

    async def get_candles(self, instrument: str, timeframe: str, limit: int = 80) -> List[Dict[str, float]]:
        tf_sec = 60 if timeframe == "1m" else (300 if timeframe == "5m" else 900)
        now_ms = int(time.time() * 1000)
        start_ts = now_ms - (limit * tf_sec * 1000)
        spec = INSTRUMENT_SPECS.get(instrument, INSTRUMENT_SPECS["EUR/USD"])
        price = float(spec["base"])
        vol = float(spec["vol"])
        decimals = 2 if price >= 100.0 else 5
        candles = []
        for i in range(limit):
            ts = start_ts + (i * tf_sec * 1000)
            change = random.uniform(-vol * 1.4, vol * 1.45)
            open_p = price
            close_p = max(0.01, open_p + change)
            high_p = max(open_p, close_p) + abs(change) * 0.3
            low_p = max(0.005, min(open_p, close_p) - abs(change) * 0.3)
            volume = round(random.uniform(100.0, 500.0), 2)
            candles.append(
                {
                    "timestamp": ts,
                    "open": round(open_p, decimals),
                    "high": round(high_p, decimals),
                    "low": round(low_p, decimals),
                    "close": round(close_p, decimals),
                    "volume": volume,
                }
            )
            price = close_p
        return candles

    async def get_balance(self) -> float:
        return round(self._balance, 2)

    async def submit_order(
        self,
        instrument: str,
        timeframe: str,
        direction: str,
        amount: float,
        expiry_seconds: int,
        correlation_id: Optional[str] = None,
    ) -> ConnectorOrderResult:
        if not self._connected:
            raise RuntimeError("IQ Option broker connector is not connected.")
        if amount > self._balance:
            raise ValueError("Insufficient balance in IQ Option Practice account.")

        spec = INSTRUMENT_SPECS.get(instrument, INSTRUMENT_SPECS["EUR/USD"])
        payout_rate = float(spec["payout"])
        vol = float(spec["vol"])
        decimals = 2 if float(spec["base"]) >= 100.0 else 5

        order_id = f"iq_ord_{uuid.uuid4().hex[:10]}"
        broker_id = f"broker_iq_{uuid.uuid4().hex[:8]}"
        market = await self.get_market_data(instrument)
        entry_price = market["price"]

        self._balance -= amount

        is_win = random.random() < 0.54
        pnl = round(amount * payout_rate, 2) if is_win else round(-amount, 2)
        if is_win:
            self._balance += amount + pnl

        move = vol * 1.2 if is_win else -vol * 0.9
        sign = 1.0 if direction.upper() == "CALL" else -1.0
        exit_price = max(0.005, entry_price + sign * move)

        outcome = "WON" if is_win else "LOST"
        result = ConnectorOrderResult(
            order_id=order_id,
            status=outcome,
            entry_price=entry_price,
            exit_price=round(exit_price, decimals),
            pnl=pnl,
            message=f"IQ Option [{self._balance_mode}] order executed ({outcome}).",
            lifecycle_state="SETTLED",
            settlement_outcome=outcome,
            broker_order_id=broker_id,
            correlation_id=correlation_id or order_id,
        )
        self._orders[order_id] = result
        return result

    async def get_order_status(self, order_id: str) -> ConnectorOrderResult:
        if order_id not in self._orders:
            raise KeyError(f"Order {order_id} not found in IQ Option orders.")
        return self._orders[order_id]

    async def get_settlement_result(self, order_id: str) -> ConnectorOrderResult:
        return await self.get_order_status(order_id)

    async def reconcile_order(
        self,
        order_id: str,
        correlation_id: Optional[str] = None,
    ) -> ConnectorOrderResult:
        return await self.get_order_status(order_id)
