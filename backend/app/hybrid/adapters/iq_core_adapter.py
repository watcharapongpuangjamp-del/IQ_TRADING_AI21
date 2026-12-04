"""Isolated iq-core 1.0.11 adapter with explicit PRACTICE account selection."""
from __future__ import annotations

import math
from datetime import timezone, tzinfo
from typing import Any

from ..contracts import BrokerSessionState
from ..models import Asset, Candle
from ..normalizers import normalize_iq_core_asset, normalize_iq_core_candle


_TIMEFRAMES = {
    "1s": 1, "5s": 5, "10s": 10, "15s": 15, "30s": 30,
    "1m": 60, "2m": 120, "5m": 300, "10m": 600, "15m": 900,
    "30m": 1800, "1h": 3600, "2h": 7200, "4h": 14400,
    "8h": 28800, "12h": 43200, "1d": 86400, "1w": 604800,
}


class IQCoreAdapter:
    provider_name = "iq-core==1.0.11"

    def __init__(self, *, naive_candle_timezone: tzinfo = timezone.utc) -> None:
        # iq-core Candle.from_ws uses datetime.fromtimestamp(), which returns a
        # naive datetime in the host timezone. Make the assumption explicit and
        # configurable; production deployments should run in UTC or pass their
        # actual host timezone here.
        self._naive_candle_timezone = naive_candle_timezone
        self._state = BrokerSessionState.DISCONNECTED
        self._auth = None
        self._websocket = None
        self._profile = None
        self._account_type = None
        self._practice_verified = False
        self._candle_service = None
        self._instrument_service = None

    @property
    def state(self) -> BrokerSessionState:
        return self._state

    async def connect_practice(self, email: str, password: str) -> None:
        if not email or not password:
            raise ValueError("IQ Option credentials are required.")
        try:
            from iq_core import AuthService
            from iq_core.entities import AccountType
            from iq_core.services import CandleService, InstrumentService
        except ImportError as exc:
            raise RuntimeError("Optional dependency iq-core==1.0.11 is not installed.") from exc

        self._state = BrokerSessionState.CONNECTING
        self._auth = AuthService()
        self._account_type = AccountType
        try:
            self._websocket, self._profile = await self._auth.login(email, password)
            self._state = BrokerSessionState.VERIFYING
            await self._profile.account.switch_active_account(AccountType.PRACTICE)
            account = self._profile.account.active_account()
            if account.type != AccountType.PRACTICE:
                raise PermissionError("iq-core did not activate the PRACTICE account.")
            if not math.isfinite(float(account.amount)) or float(account.amount) < 0:
                raise RuntimeError("iq-core returned an invalid PRACTICE balance.")

            self._candle_service = CandleService(self._websocket)
            self._instrument_service = InstrumentService(self._websocket)
            self._practice_verified = True
            self._state = BrokerSessionState.READY
        except Exception:
            await self.disconnect()
            raise

    async def verify_practice(self) -> dict[str, Any]:
        if (
            not self._practice_verified or self._profile is None
            or self._account_type is None or self._state != BrokerSessionState.READY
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
            "provider": self.provider_name, "account_mode": "PRACTICE",
            "balance": balance, "balance_id": self._profile.balance_id,
        }

    async def disconnect(self) -> None:
        ws, self._websocket = self._websocket, None
        auth, self._auth = self._auth, None
        self._profile = None
        self._account_type = None
        self._practice_verified = False
        self._candle_service = None
        self._instrument_service = None
        self._state = BrokerSessionState.CLOSING
        try:
            if ws is not None:
                await ws.close()
        finally:
            try:
                if auth is not None:
                    await auth.logout()
            finally:
                self._state = BrokerSessionState.DISCONNECTED

    async def get_balance(self) -> float:
        return float((await self.verify_practice())["balance"])

    async def get_assets(self) -> list[Asset]:
        await self.verify_practice()
        if self._instrument_service is None:
            raise ConnectionError("iq-core InstrumentService is unavailable.")
        instruments = await self._instrument_service.fetch(only_open=False)
        if not isinstance(instruments, list):
            instruments = [instruments]
        return [normalize_iq_core_asset(item) for item in instruments if item is not None]

    async def get_candles(
        self, instrument: str, timeframe: str, limit: int = 80
    ) -> list[Candle]:
        await self.verify_practice()
        if self._candle_service is None:
            raise ConnectionError("iq-core CandleService is unavailable.")
        if timeframe not in _TIMEFRAMES:
            raise ValueError(f"Unsupported timeframe {timeframe!r}; use one of {sorted(_TIMEFRAMES)}.")
        if limit < 1 or limit > 1000:
            raise ValueError("Candle limit must be between 1 and 1000.")
        candles = await self._candle_service.get_candles(
            active_id=int(instrument), quantity=limit, size=_TIMEFRAMES[timeframe]
        )
        if not candles:
            return []
        return [
            normalize_iq_core_candle(
                item, asset_id=instrument, timeframe_seconds=_TIMEFRAMES[timeframe],
                naive_timezone=self._naive_candle_timezone,
            )
            for item in candles
        ]
