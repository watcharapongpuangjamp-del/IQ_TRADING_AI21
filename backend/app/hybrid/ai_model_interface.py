"""Provider-neutral model inference contract and safe model result wrapper."""
from __future__ import annotations

from typing import Protocol, runtime_checkable

from .ai_signal_gateway import AISignal, FeatureSet, SignalGateway, SignalValidation


@runtime_checkable
class AIModel(Protocol):
    model_id: str

    def predict(self, features: FeatureSet) -> AISignal: ...


class ModelInferenceService:
    """Runs an injected model and validates its output; no implicit network calls."""

    def __init__(self, model: AIModel, gateway: SignalGateway) -> None:
        if not model.model_id.strip():
            raise ValueError("Model must declare a non-empty model_id")
        self.model = model
        self.gateway = gateway

    def infer(self, features: FeatureSet, *, now=None) -> SignalValidation:
        signal = self.model.predict(features)
        if signal.model_id != self.model.model_id:
            raise ValueError("Model output model_id does not match loaded model")
        return self.gateway.validate(signal, features, now=now)
