from __future__ import annotations
from .contracts import Provider
from .session_registry import SESSION_REGISTRY

def create_practice_adapter(provider: Provider | str, *, allow_practice_orders: bool = False):
    """Create the selected adapter without connecting; imports are lazy."""
    selected = Provider(provider)
    if SESSION_REGISTRY.active_provider is not None:
        raise RuntimeError(
            f"Provider {SESSION_REGISTRY.active_provider!r} already owns the session; close it first"
        )
    if selected is Provider.IQAIR:
        from .adapters.iqair_adapter import IqairPracticeAdapter
        return IqairPracticeAdapter(allow_practice_orders=allow_practice_orders)
    if selected is Provider.IQ_CORE:
        from .adapters.iq_core_adapter import IqCorePracticeAdapter
        return IqCorePracticeAdapter(allow_practice_orders=allow_practice_orders)
    raise ValueError(f"Unsupported provider: {selected}")
