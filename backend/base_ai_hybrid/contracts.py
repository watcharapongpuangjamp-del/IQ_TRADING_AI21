from __future__ import annotations
from dataclasses import dataclass
from enum import Enum

class AccountMode(str, Enum):
    PRACTICE = "PRACTICE"
    REAL = "REAL"

class Provider(str, Enum):
    IQAIR = "iqair"
    IQ_CORE = "iq_core"

class TradingDisabledError(RuntimeError):
    """Raised when order execution has not been explicitly enabled."""

class AccountModeError(RuntimeError):
    """Raised unless the broker positively confirms PRACTICE mode."""

class SessionAlreadyActiveError(RuntimeError):
    """Raised if another provider already owns the runtime session."""

@dataclass(frozen=True, slots=True)
class SessionSnapshot:
    provider: Provider
    account_mode: AccountMode
    account_id: str
    balance: float | None
    currency: str | None
    connected: bool
    def __post_init__(self) -> None:
        if self.account_mode is not AccountMode.PRACTICE:
            raise AccountModeError("Base AI Hybrid Module only accepts PRACTICE sessions")
        if not self.connected:
            raise ValueError("Session snapshot must represent a connected session")

@dataclass(frozen=True, slots=True)
class OrderIntent:
    asset: str
    side: str
    amount: float
    product: str
    expiry_seconds: int
    def validate(self) -> None:
        if not self.asset.strip():
            raise ValueError("asset is required")
        if self.side.lower() not in {"call", "put"}:
            raise ValueError("side must be CALL or PUT")
        if self.amount <= 0:
            raise ValueError("amount must be positive")
        if self.expiry_seconds <= 0:
            raise ValueError("expiry_seconds must be positive")
