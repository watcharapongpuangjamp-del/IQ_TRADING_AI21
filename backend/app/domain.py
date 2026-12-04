from dataclasses import dataclass, field
from enum import Enum
from typing import List


class ExecutionMode(str, Enum):
    SIMULATION = "SIMULATION"
    DEMO = "DEMO"
    LIVE = "LIVE"


class TradeDirection(str, Enum):
    CALL = "CALL"
    PUT = "PUT"
    NO_TRADE = "NO_TRADE"


class TradeStatus(str, Enum):
    OPEN = "OPEN"
    WON = "WON"
    LOST = "LOST"
    REJECTED = "REJECTED"
    CANCELLED = "CANCELLED"
    PENDING = "PENDING"
    FAILED = "FAILED"
    UNKNOWN = "UNKNOWN"


class OrderLifecycleState(str, Enum):
    CREATED = "CREATED"
    VALIDATED = "VALIDATED"
    AUTHORIZED = "AUTHORIZED"
    SUBMITTED = "SUBMITTED"
    ACCEPTED = "ACCEPTED"
    PENDING = "PENDING"
    SETTLED = "SETTLED"
    REJECTED = "REJECTED"
    FAILED = "FAILED"
    UNKNOWN = "UNKNOWN"


UNRESOLVED_LIFECYCLE_STATES = (
    OrderLifecycleState.PENDING.value,
    OrderLifecycleState.UNKNOWN.value,
)


class MarketRegime(str, Enum):
    TRENDING_UP = "TRENDING_UP"
    TRENDING_DOWN = "TRENDING_DOWN"
    RANGING = "RANGING"
    HIGH_VOLATILITY = "HIGH_VOLATILITY"
    STRONG_TREND = "STRONG_TREND"
    WEAK_TREND = "WEAK_TREND"
    SIDEWAYS = "SIDEWAYS"
    LOW_VOLATILITY = "LOW_VOLATILITY"
    BREAKOUT = "BREAKOUT"
    REVERSAL = "REVERSAL"
    UNKNOWN = "UNKNOWN"


class AlignmentState(str, Enum):
    ALIGNED_BULLISH = "ALIGNED_BULLISH"
    ALIGNED_BEARISH = "ALIGNED_BEARISH"
    MIXED = "MIXED"
    CONFLICTING = "CONFLICTING"


class ModelStatus(str, Enum):
    CANDIDATE = "CANDIDATE"
    VALIDATED = "VALIDATED"
    ACTIVE = "ACTIVE"
    REJECTED = "REJECTED"


class DriftStatus(str, Enum):
    HEALTHY = "HEALTHY"
    WARNING = "WARNING"
    DRIFT_DETECTED = "DRIFT_DETECTED"


@dataclass
class StrategyConfig:
    name: str = "EMA-RSI Momentum"
    instrument: str = "EUR/USD"
    timeframe: str = "1m"
    trade_amount: float = 25.0
    expiry_seconds: int = 60
    rsi_period: int = 14
    rsi_oversold: int = 30
    rsi_overbought: int = 70
    ema_fast: int = 9
    ema_slow: int = 21
    sma_fast: int = 10
    sma_slow: int = 30
    macd_fast: int = 12
    macd_slow: int = 26
    macd_signal: int = 9
    bb_period: int = 20
    bb_std_dev: float = 2.0
    min_confidence: int = 65


@dataclass(frozen=True)
class StrategyModuleProfile:
    strategy_id: str
    name: str
    description: str
    target_regimes: List[str]
    entry_conditions: str
    exit_conditions: str
    risk_parameters: str
    win_rate: float
    profit_factor: float
    max_drawdown: float
    sample_count: int
    expected_value: float
    regime_fit_score: float
    selection_score: float
    selected: bool = False
    default_config: StrategyConfig = field(default_factory=StrategyConfig)
    bayesian_expected_value: float = 0.0
    empirical_settled_trades: int = 0
    empirical_win_rate: float = 50.0
    regime_empirical_trades: int = 0
    regime_empirical_win_rate: float = 50.0
    health_status: str = "WARMING"


@dataclass(frozen=True)
class StrategySelectionReport:
    selected_strategy_id: str
    selected_strategy_name: str
    auto_selected: bool
    current_regime: MarketRegime
    selection_reason: str
    strategies: List[StrategyModuleProfile]


@dataclass(frozen=True)
class TechnicalSnapshot:
    rsi: float
    macd_line: float
    macd_signal: float
    macd_histogram: float
    ema_fast: float
    ema_slow: float
    bb_upper: float
    bb_middle: float
    bb_lower: float
    atr: float
    volatility_pct: float
    trend_strength: float
    support_level: float
    resistance_level: float
    candlestick_pattern: str
    regime: MarketRegime
    sma_fast: float = 0.0
    sma_slow: float = 0.0
    adx: float = 0.0
    plus_di: float = 0.0
    minus_di: float = 0.0
    stochastic_k: float = 50.0
    stochastic_d: float = 50.0
    vwap: float = 0.0
    vwap_reliable: bool = False


@dataclass(frozen=True)
class SignalResult:
    instrument: str
    timeframe: str
    direction: TradeDirection
    calibrated_probability: float
    confidence_score: int
    supporting_evidence: List[str] = field(default_factory=list)
    contradicting_evidence: List[str] = field(default_factory=list)
    market_regime: MarketRegime = MarketRegime.RANGING
    risk_assessment: str = ""
    explanation: str = ""
    expires_at_ms: int = 0
    technical_snapshot: TechnicalSnapshot | None = None


@dataclass(frozen=True)
class DataQualityReport:
    valid: bool
    reason: str
    candle_count: int
    gap_count: int = 0
    outlier_count: int = 0
    duplicate_count: int = 0


@dataclass(frozen=True)
class TimeframeIntelligence:
    timeframe: str
    trend_bias: TradeDirection
    regime: MarketRegime
    rsi: float
    ema_fast: float
    ema_slow: float
    sma_fast: float
    sma_slow: float
    macd_histogram: float
    trend_strength: float
    latest_close: float


@dataclass(frozen=True)
class MultiTimeframeReport:
    instrument: str
    primary_timeframe: str
    alignment_state: AlignmentState
    alignment_score: int
    higher_tf_bias: TradeDirection
    timeframe_summaries: List[TimeframeIntelligence] = field(default_factory=list)
    alignment_notes: List[str] = field(default_factory=list)


@dataclass(frozen=True)
class ReplayState:
    session_id: str
    instrument: str
    timeframe: str
    cursor_index: int
    total_bars: int
    cursor_timestamp: int
    active: bool


@dataclass
class RiskPolicyConfig:
    max_trade_amount: float = 100.0
    max_daily_loss: float = 250.0
    max_drawdown: float = 350.0
    max_consecutive_losses: int = 3
    max_daily_trades: int = 30
    max_portfolio_exposure: float = 500.0
    cooldown_minutes: int = 15
    emergency_stopped: bool = False
    auto_trade_enabled: bool = False
