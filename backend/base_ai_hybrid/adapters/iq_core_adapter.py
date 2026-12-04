from __future__ import annotations
from typing import Any
from ..contracts import AccountMode, Provider, SessionSnapshot
from ..session_registry import SESSION_REGISTRY
from .base import PracticeAdapter

class IqCorePracticeAdapter(PracticeAdapter):
    """Clean async adapter around iq-core==1.0.11."""
    provider = Provider.IQ_CORE

    def __init__(self, *, allow_practice_orders: bool = False) -> None:
        super().__init__(allow_practice_orders=allow_practice_orders)
        self._auth: Any | None = None
        self._ws: Any | None = None
        self._profile: Any | None = None

    async def connect_practice(self, email: str, password: str) -> SessionSnapshot:
        if self._connected:
            return self.snapshot
        from iq_core.services.auth_service import AuthService
        from iq_core.entities.account import AccountType
        auth = AuthService()
        ws, profile = await auth.login(email, password)
        try:
            account_service = profile.account
            await account_service.switch_active_account(AccountType.PRACTICE)
            active = account_service.active_account()
            if active.type is not AccountType.PRACTICE:
                raise RuntimeError(f"iq-core did not confirm PRACTICE account: {active.type!r}")
            self._auth, self._ws, self._profile = auth, ws, profile
            self._snapshot = SessionSnapshot(
                provider=self.provider, account_mode=AccountMode.PRACTICE,
                account_id=str(active.id), balance=float(active.amount),
                currency=str(active.currency), connected=True,
            )
            SESSION_REGISTRY.activate(self)
            self._connected = True
            return self._snapshot
        except Exception:
            try:
                await ws.close()
            finally:
                await auth.logout()
            raise

    async def get_balance(self) -> float:
        self._require_practice()
        assert self._profile is not None
        active = self._profile.account.active_account()
        if active.type.name != AccountMode.PRACTICE.value:
            raise RuntimeError("PRACTICE mode changed or could not be verified")
        return float(active.amount)

    async def get_candles(self, asset_id: int, timeframe_seconds: int, count: int) -> list[Any]:
        self._require_practice()
        assert self._ws is not None and self._profile is not None
        from iq_core.services.candle_service import CandleService
        active = self._profile.account.active_account()
        if active.type.name != AccountMode.PRACTICE.value:
            raise RuntimeError("PRACTICE mode changed or could not be verified")
        candles = await CandleService(self._ws).get_candles(
            active_id=asset_id, quantity=count, size=timeframe_seconds
        )
        return list(candles or [])

    async def close(self) -> None:
        ws, auth = self._ws, self._auth
        self._ws = self._auth = self._profile = None
        try:
            if ws is not None:
                await ws.close()
        finally:
            if auth is not None:
                await auth.logout()
            self._connected = False
            self._snapshot = None
            SESSION_REGISTRY.release(self)

    async def submit_order(self, intent: Any) -> Any:
        self._require_order_permission()
        intent.validate()
        assert self._profile is not None
        active = self._profile.account.active_account()
        if active.type.name != AccountMode.PRACTICE.value:
            raise RuntimeError("Order blocked: broker did not confirm PRACTICE")
        raise NotImplementedError(
            "PRACTICE execution mapping is pending verified product, acceptance and settlement tests"
        )
