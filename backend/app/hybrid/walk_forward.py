"""Chronological walk-forward split utilities; no random shuffling."""
from __future__ import annotations

from dataclasses import dataclass
from typing import Sequence, TypeVar


T = TypeVar("T")


@dataclass(frozen=True, slots=True)
class WalkForwardFold:
    train_start: int
    train_end: int
    test_start: int
    test_end: int


def walk_forward_folds(
    items: Sequence[T], *, train_size: int, test_size: int, step_size: int | None = None,
) -> tuple[WalkForwardFold, ...]:
    if train_size < 1 or test_size < 1:
        raise ValueError("train_size and test_size must be positive")
    step = test_size if step_size is None else step_size
    if step < 1:
        raise ValueError("step_size must be positive")
    folds = []
    train_start = 0
    while train_start + train_size + test_size <= len(items):
        train_end = train_start + train_size
        test_end = train_end + test_size
        folds.append(WalkForwardFold(train_start, train_end, train_end, test_end))
        train_start += step
    return tuple(folds)
