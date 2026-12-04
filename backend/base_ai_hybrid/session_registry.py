from __future__ import annotations
from threading import RLock
from typing import Any
from .contracts import SessionAlreadyActiveError

class SingleProviderSession:
    """One provider owns the runtime at a time; switching requires close/logout."""
    def __init__(self) -> None:
        self._lock = RLock()
        self._adapter: Any | None = None

    def activate(self, adapter: Any) -> None:
        with self._lock:
            if self._adapter is not None and self._adapter is not adapter:
                raise SessionAlreadyActiveError(
                    "Close the active provider session before activating another provider"
                )
            self._adapter = adapter

    def release(self, adapter: Any) -> None:
        with self._lock:
            if self._adapter is adapter:
                self._adapter = None

    @property
    def active_provider(self) -> str | None:
        with self._lock:
            return None if self._adapter is None else self._adapter.provider.value

SESSION_REGISTRY = SingleProviderSession()
