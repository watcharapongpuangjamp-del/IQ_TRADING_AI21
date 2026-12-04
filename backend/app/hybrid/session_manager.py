"""Single-session coordinator for the PRACTICE-only hybrid module.

Only one provider adapter may own the IQ Option session at a time. Switching
provider requires a completed disconnect; adapters never share client objects.
"""
from __future__ import annotations

import asyncio
from typing import Optional

from .contracts import BrokerSessionState, UnifiedBroker


class PracticeSessionManager:
    def __init__(self) -> None:
        self._lock = asyncio.Lock()
        self._active: Optional[UnifiedBroker] = None

    @property
    def active_provider(self) -> Optional[str]:
        return self._active.provider_name if self._active else None

    async def connect(self, adapter: UnifiedBroker, email: str, password: str) -> dict:
        async with self._lock:
            if self._active is not None:
                if self._active is adapter and self._active.state == BrokerSessionState.READY:
                    return await adapter.verify_practice()
                raise RuntimeError(
                    f"Provider {self._active.provider_name} owns the session. "
                    "Disconnect it completely before selecting another provider."
                )
            await adapter.connect_practice(email, password)
            verification = await adapter.verify_practice()
            self._active = adapter
            return verification

    async def disconnect(self) -> None:
        async with self._lock:
            active = self._active
            if active is None:
                return
            try:
                await active.disconnect()
            finally:
                self._active = None

    def require_active(self) -> UnifiedBroker:
        if self._active is None or self._active.state != BrokerSessionState.READY:
            raise ConnectionError("No verified PRACTICE broker session is active.")
        return self._active
