"""Provider-neutral contracts for isolated IQ Option API adapters.

The contract intentionally exposes PRACTICE only in this initial milestone.
No REAL account enum or execution method is provided.
"""
from __future__ import annotations

from dataclasses import dataclass
from enum import Enum
from typing import Any, Protocol, runtime_checkable


class AccountMode(str, Enum):
    PRACTICE = "PRACTICE"


class BrokerSessionState(str, Enum):
    DISCONNECTED = "DISCONNECTED"
    CONNECTING = "CONNECTING"
    VERIFYING = "VERIFYING"
    READY = "READY"
    DEGRADED = "DEGRADED"
    CLOSING = "CLOSING"


@dataclass(frozen=True)
class BrokerCapabilities:
    provider: str
    account_mode: AccountMode
    market_data: bool
    candles: bool
    binary_orders: bool
    digital_orders: bool
    order_status: bool
    settlement: bool


@runtime_checkable
class UnifiedBroker(Protocol):
    """Normalized boundary; provider-specific objects never escape adapters."""

    @property
    def provider_name(self) -> str: ...

    @property
    def state(self) -> BrokerSessionState: ...

    async def connect_practice(self, email: str, password: str) -> None: ...

    async def verify_practice(self) -> dict[str, Any]: ...

    async def disconnect(self) -> None: ...

    async def get_balance(self) -> float: ...

    async def get_candles(
        self, instrument: str, timeframe: str, limit: int
    ) -> list[dict[str, Any]]: ...
