from __future__ import annotations
import asyncio
from typing import Any
from ..contracts import AccountMode, Provider, SessionSnapshot
from ..session_registry import SESSION_REGISTRY
from .base import PracticeAdapter

class IqairPracticeAdapter(PracticeAdapter):
    """Clean adapter around iqair==1.0.0; raw client is not exposed."""
    provider = Provider.IQAIR

    def __init__(self, *, allow_practice_orders: bool = False) -> None:
        super().__init__(allow_practice_orders=allow_practice_orders)
        self._client: Any | None = None

    async def connect_practice(self, email: str, password: str) -> SessionSnapshot:
        if self._connected:
            return self.snapshot
        from iqair.client import IQOptionClient
        client = IQOptionClient(email, password)
        ok, reason = await asyncio.to_thread(client.connect)
        if not ok:
            raise ConnectionError(f"iqair connection failed: {reason}")
        try:
            await asyncio.to_thread(client.change_balance, "PRACTICE")
            mode = await asyncio.to_thread(client.get_balance_mode)
            if str(mode).upper() != AccountMode.PRACTICE.value:
                raise RuntimeError(f"Broker did not confirm PRACTICE mode: {mode!r}")
            balances = await asyncio.to_thread(client.get_balances)
            rows = balances.get("msg", []) if isinstance(balances, dict) else []
            practice = next((b for b in rows if int(b.get("type", -1)) == 4), None)
            if practice is None:
                profile = await asyncio.to_thread(client.get_profile_ansyc)
                practice = next((b for b in profile.get("balances", []) if int(b.get("type", -1)) == 4), None)
            if practice is None:
                raise RuntimeError("Broker did not return a PRACTICE balance record")
            self._client = client
            self._snapshot = SessionSnapshot(
                provider=self.provider, account_mode=AccountMode.PRACTICE,
                account_id=str(practice["id"]), balance=float(practice.get("amount", 0.0)),
                currency=str(practice.get("currency", "")) or None, connected=True,
            )
            SESSION_REGISTRY.activate(self)
            self._connected = True
            return self._snapshot
        except Exception:
            try:
                await asyncio.to_thread(client.api.close)
            except Exception:
                pass
            raise

    async def get_balance(self) -> float:
        self._require_practice()
        assert self._client is not None
        mode = await asyncio.to_thread(self._client.get_balance_mode)
        if str(mode).upper() != AccountMode.PRACTICE.value:
            raise RuntimeError("PRACTICE mode changed or could not be verified")
        return float(await asyncio.to_thread(self._client.get_balance))

    async def get_candles(self, asset_id: int, timeframe_seconds: int, count: int) -> list[Any]:
        self._require_practice()
        assert self._client is not None
        mode = await asyncio.to_thread(self._client.get_balance_mode)
        if str(mode).upper() != AccountMode.PRACTICE.value:
            raise RuntimeError("PRACTICE mode changed or could not be verified")
        server_time = await asyncio.to_thread(self._client.get_server_timestamp)
        raw = await asyncio.to_thread(
            self._client.get_candles, asset_id, timeframe_seconds, count, int(server_time)
        )
        return list(raw or [])

    async def close(self) -> None:
        client, self._client = self._client, None
        try:
            if client is not None:
                await asyncio.to_thread(client.api.close)
        finally:
            self._connected = False
            self._snapshot = None
            SESSION_REGISTRY.release(self)

    async def submit_order(self, intent: Any) -> Any:
        self._require_order_permission()
        intent.validate()
        assert self._client is not None
        mode = await asyncio.to_thread(self._client.get_balance_mode)
        if str(mode).upper() != AccountMode.PRACTICE.value:
            raise RuntimeError("Order blocked: broker did not confirm PRACTICE")
        raise NotImplementedError(
            "PRACTICE execution mapping is pending verified product, acceptance and settlement tests"
        )
