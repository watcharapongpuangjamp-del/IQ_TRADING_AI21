"""iqair adapter entry point.

The existing production-tested-in-code connector remains the implementation
source during this extraction milestone. This adapter delegates only through
its public connector contract and does not expose iqair internals.
"""
from __future__ import annotations

from typing import Any

from app.connectors.iqoption_broker import IQOptionBrokerConnector
from ..contracts import BrokerSessionState


class IQAirAdapter:
    provider_name = "iqair==1.0.0"

    def __init__(self) -> None:
        self._connector = IQOptionBrokerConnector(balance_mode="PRACTICE")

    @property
    def state(self) -> BrokerSessionState:
        if self._connector.connected and self._connector.account_mode == "PRACTICE":
            return BrokerSessionState.READY
        if self._connector.account_mode == "CONNECTING":
            return BrokerSessionState.CONNECTING
        if self._connector.account_mode == "DEGRADED":
            return BrokerSessionState.DEGRADED
        return BrokerSessionState.DISCONNECTED

    async def connect_practice(self, email: str, password: str) -> None:
        await self._connector.connect_with_credentials(email, password)
        if not self._connector.connected or self._connector.account_mode != "PRACTICE":
            await self._connector.disconnect()
            raise PermissionError("iqair session did not verify PRACTICE mode.")

    async def verify_practice(self) -> dict[str, Any]:
        if not self._connector.connected or self._connector.account_mode != "PRACTICE":
            raise PermissionError("iqair PRACTICE session is not verified.")
        return {
            "provider": self.provider_name,
            "account_mode": "PRACTICE",
            "balance": await self._connector.get_balance(),
        }

    async def disconnect(self) -> None:
        await self._connector.disconnect()

    async def get_balance(self) -> float:
        return await self._connector.get_balance()

    async def get_candles(self, instrument: str, timeframe: str, limit: int) -> list[dict[str, Any]]:
        return await self._connector.get_candles(instrument, timeframe, limit)
