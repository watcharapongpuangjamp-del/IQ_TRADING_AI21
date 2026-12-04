"""Isolated iq-core 1.0.11 adapter with explicit PRACTICE account selection.

This adapter owns its AuthService, WebSocket and Profile. It never shares state
with iqair. REAL is not selected or exposed by this adapter.
"""
from __future__ import annotations

import math
from typing import Any

from ..contracts import BrokerSessionState


class IQCoreAdapter:
    provider_name = "iq-core==1.0.11"

    def __init__(self) -> None:
        self._state = BrokerSessionState.DISCONNECTED
        self._auth = None
        self._websocket = None
        self._profile = None
        self._account_type = None
        self._practice_verified = False

    @property
    def state(self) -> BrokerSessionState:
        return self._state

    async def connect_practice(self, email: str, password: str) -> None:
        if not email or not password:
            raise ValueError("IQ Option credentials are required.")
        try:
            from iq_core import AuthService
            from iq_core.entities import AccountType
        except ImportError as exc:
            raise RuntimeError(
                "Optional dependency iq-core==1.0.11 is not installed. "
                "Install it only in the isolated test environment first."
            ) from exc

        self._state = BrokerSessionState.CONNECTING
        self._auth = AuthService()
        self._account_type = AccountType
        try:
            self._websocket, self._profile = await self._auth.login(email, password)
            self._state = BrokerSessionState.VERIFYING

            # iq-core loads the account list during AuthService.login().
            # Explicitly select PRACTICE on this authenticated session.
            await self._profile.account.switch_active_account(AccountType.PRACTICE)
            account = self._profile.account.active_account()
            if account.type != AccountType.PRACTICE:
                raise PermissionError("iq-core did not activate the PRACTICE account.")
            if not math.isfinite(float(account.amount)) or float(account.amount) < 0:
                raise RuntimeError("iq-core returned an invalid PRACTICE balance.")

            self._practice_verified = True
            self._state = BrokerSessionState.READY
        except Exception:
            await self.disconnect()
            raise

    async def verify_practice(self) -> dict[str, Any]:
        if (
            not self._practice_verified
            or self._profile is None
            or self._account_type is None
            or self._state != BrokerSessionState.READY
        ):
            raise PermissionError("iq-core PRACTICE session is not verified.")

        account = self._profile.account.active_account()
        if account.type != self._account_type.PRACTICE:
            self._practice_verified = False
            self._state = BrokerSessionState.DEGRADED
            raise PermissionError("Active account changed; refusing non-PRACTICE operation.")

        balance = float(account.amount)
        if not math.isfinite(balance) or balance < 0:
            self._practice_verified = False
            self._state = BrokerSessionState.DEGRADED
            raise RuntimeError("Invalid PRACTICE balance returned by iq-core.")

        return {
            "provider": self.provider_name,
            "account_mode": "PRACTICE",
            "balance": balance,
            "balance_id": self._profile.balance_id,
        }

    async def disconnect(self) -> None:
        ws, self._websocket = self._websocket, None
        auth, self._auth = self._auth, None
        self._profile = None
        self._account_type = None
        self._practice_verified = False
        self._state = BrokerSessionState.CLOSING
        try:
            if ws is not None:
                await ws.close()
        finally:
            if auth is not None:
                await auth.logout()
            self._state = BrokerSessionState.DISCONNECTED

    async def get_balance(self) -> float:
        verification = await self.verify_practice()
        return float(verification["balance"])

    async def get_candles(
        self, instrument: str, timeframe: str, limit: int
    ) -> list[dict[str, Any]]:
        # Market-data normalization is deliberately staged after account
        # verification and a dedicated contract test for Instrument/Candle models.
        await self.verify_practice()
        raise NotImplementedError(
            "iq-core candle normalization is the next adapter milestone; "
            "raw provider entities are not exposed to the hybrid core."
        )
