from __future__ import annotations
from abc import ABC, abstractmethod
from typing import Any
from ..contracts import AccountMode, Provider, SessionSnapshot, TradingDisabledError

class PracticeAdapter(ABC):
    provider: Provider
    def __init__(self, *, allow_practice_orders: bool = False) -> None:
        self.allow_practice_orders = allow_practice_orders
        self._connected = False
        self._snapshot: SessionSnapshot | None = None

    @property
    def snapshot(self) -> SessionSnapshot:
        if not self._connected or self._snapshot is None:
            raise RuntimeError("Provider is not connected")
        return self._snapshot

    def _require_practice(self) -> None:
        if not self._connected or self._snapshot is None:
            raise RuntimeError("Provider is not connected")
        if self._snapshot.account_mode is not AccountMode.PRACTICE:
            raise RuntimeError("Non-PRACTICE session rejected")

    def _require_order_permission(self) -> None:
        self._require_practice()
        if not self.allow_practice_orders:
            raise TradingDisabledError(
                "PRACTICE order execution is disabled; enable explicitly for a controlled test"
            )

    @abstractmethod
    async def connect_practice(self, email: str, password: str) -> SessionSnapshot: ...
    @abstractmethod
    async def close(self) -> None: ...
    @abstractmethod
    async def get_balance(self) -> float: ...
    @abstractmethod
    async def get_candles(self, asset_id: int, timeframe_seconds: int, count: int) -> list[Any]: ...
