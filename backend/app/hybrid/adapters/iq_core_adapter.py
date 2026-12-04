"""iq-core adapter scaffold.

iq-core 1.0.11 is an optional provider dependency. This adapter is deliberately
fail-closed until its installed API surface and PRACTICE account selection have
passed contract tests. It does not borrow or reuse an iqair session.
"""
from __future__ import annotations

from typing import Any

from ..contracts import BrokerSessionState


class IQCoreAdapter:
    provider_name = "iq-core==1.0.11"

    def __init__(self) -> None:
        self._state = BrokerSessionState.DISCONNECTED
        self._auth = None
        self._websocket = None
        self._profile = None

    @property
    def state(self) -> BrokerSessionState:
        return self._state

    async def connect_practice(self, email: str, password: str) -> None:
        if not email or not password:
            raise ValueError("IQ Option credentials are required.")
        try:
            from iq_core import AuthService
        except ImportError as exc:
            raise RuntimeError(
                "Optional dependency iq-core==1.0.11 is not installed. "
                "Install it only in the isolated test environment first."
            ) from exc

        self._state = BrokerSessionState.CONNECTING
        self._auth = AuthService()
        try:
            self._websocket, self._profile = await self._auth.login(email, password)
            self._state = BrokerSessionState.VERIFYING
            # The package exposes account services; exact PRACTICE selection and
            # server-confirmed balance verification are not enabled until tested.
            raise NotImplementedError(
                "iq-core login is not sufficient proof of PRACTICE selection. "
                "Complete account-service verification before enabling this adapter."
            )
        except Exception:
            await self.disconnect()
            raise

    async def verify_practice(self) -> dict[str, Any]:
        raise NotImplementedError("iq-core PRACTICE verification is not enabled yet.")

    async def disconnect(self) -> None:
        ws, self._websocket = self._websocket, None
        self._profile = None
        self._auth = None
        if ws is not None:
            try:
                await ws.close()
            finally:
                self._state = BrokerSessionState.DISCONNECTED
        else:
            self._state = BrokerSessionState.DISCONNECTED

    async def get_balance(self) -> float:
        raise NotImplementedError("iq-core balance access is not enabled before PRACTICE verification.")

    async def get_candles(self, instrument: str, timeframe: str, limit: int) -> list[dict[str, Any]]:
        raise NotImplementedError("iq-core market data is not enabled before PRACTICE verification.")
