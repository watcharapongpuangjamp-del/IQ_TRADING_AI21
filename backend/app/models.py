from datetime import datetime, timezone
from sqlalchemy import BigInteger, Boolean, DateTime, Float, Index, Integer, String, Text, UniqueConstraint
from sqlalchemy.orm import Mapped, mapped_column

from app.database import Base


def utc_now() -> datetime:
    return datetime.now(timezone.utc)


class TradingStateModel(Base):
    __tablename__ = "trading_state"

    id: Mapped[int] = mapped_column(Integer, primary_key=True, default=1)
    execution_mode: Mapped[str] = mapped_column(String(20), default="SIMULATION", nullable=False)
    simulation_balance: Mapped[float] = mapped_column(Float, default=10000.0, nullable=False)
    last_loss_epoch_ms: Mapped[int | None] = mapped_column(BigInteger, nullable=True)
    updated_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utc_now, onupdate=utc_now)


class RiskPolicyModel(Base):
    __tablename__ = "risk_policy"

    id: Mapped[int] = mapped_column(Integer, primary_key=True, default=1)
    max_trade_amount: Mapped[float] = mapped_column(Float, default=100.0, nullable=False)
    max_daily_loss: Mapped[float] = mapped_column(Float, default=250.0, nullable=False)
    max_consecutive_losses: Mapped[int] = mapped_column(Integer, default=3, nullable=False)
    max_daily_trades: Mapped[int] = mapped_column(Integer, default=30, nullable=False)
    max_portfolio_exposure: Mapped[float] = mapped_column(Float, default=500.0, nullable=False)
    cooldown_minutes: Mapped[int] = mapped_column(Integer, default=15, nullable=False)
    emergency_stopped: Mapped[bool] = mapped_column(Boolean, default=False, nullable=False)
    auto_trade_enabled: Mapped[bool] = mapped_column(Boolean, default=False, nullable=False)
    updated_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utc_now, onupdate=utc_now)


class OrderRecordModel(Base):
    __tablename__ = "orders"

    order_id: Mapped[str] = mapped_column(String(64), primary_key=True)
    idempotency_key: Mapped[str] = mapped_column(String(128), unique=True, index=True, nullable=False)
    correlation_id: Mapped[str] = mapped_column(String(64), unique=True, index=True, nullable=False)
    broker_order_id: Mapped[str | None] = mapped_column(String(64), index=True, nullable=True)
    instrument: Mapped[str] = mapped_column(String(20), nullable=False)
    timeframe: Mapped[str] = mapped_column(String(10), nullable=False)
    direction: Mapped[str] = mapped_column(String(16), nullable=False)
    mode: Mapped[str] = mapped_column(String(20), nullable=False)
    amount: Mapped[float] = mapped_column(Float, nullable=False)
    payout_rate: Mapped[float] = mapped_column(Float, default=0.85, nullable=False)
    expiry_seconds: Mapped[int] = mapped_column(Integer, default=60, nullable=False)
    entry_price: Mapped[float] = mapped_column(Float, nullable=False)
    exit_price: Mapped[float] = mapped_column(Float, default=0.0, nullable=False)
    status: Mapped[str] = mapped_column(String(20), nullable=False)
    lifecycle_state: Mapped[str] = mapped_column(String(24), default="CREATED", index=True, nullable=False)
    settlement_outcome: Mapped[str | None] = mapped_column(String(20), nullable=True)
    retry_count: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    error_detail: Mapped[str] = mapped_column(String(512), default="", nullable=False)
    reconciled_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)
    pnl: Mapped[float] = mapped_column(Float, default=0.0, nullable=False)
    strategy_name: Mapped[str] = mapped_column(String(80), default="Market Regime Adaptive", nullable=False)
    market_regime: Mapped[str] = mapped_column(String(32), default="UNKNOWN", nullable=False)
    date_key: Mapped[str] = mapped_column(String(10), index=True, nullable=False)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utc_now)
    updated_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utc_now, onupdate=utc_now)


class OrderLifecycleEventModel(Base):
    __tablename__ = "order_lifecycle_events"

    event_id: Mapped[str] = mapped_column(String(64), primary_key=True)
    order_id: Mapped[str] = mapped_column(String(64), index=True, nullable=False)
    correlation_id: Mapped[str] = mapped_column(String(64), index=True, nullable=False)
    from_state: Mapped[str | None] = mapped_column(String(24), nullable=True)
    to_state: Mapped[str] = mapped_column(String(24), nullable=False)
    detail: Mapped[str] = mapped_column(String(512), default="", nullable=False)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utc_now, nullable=False)


class DailySummaryModel(Base):
    __tablename__ = "daily_summaries"

    date_key: Mapped[str] = mapped_column(String(10), primary_key=True)
    total_trades: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    wins: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    losses: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    net_pnl: Mapped[float] = mapped_column(Float, default=0.0, nullable=False)
    consecutive_losses: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    peak_drawdown: Mapped[float] = mapped_column(Float, default=0.0, nullable=False)
    updated_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utc_now, onupdate=utc_now)


class HistoricalCandleModel(Base):
    __tablename__ = "historical_candles"
    __table_args__ = (
        UniqueConstraint("instrument", "timeframe", "timestamp", name="uq_candle_series_ts"),
        Index("ix_candle_lookup", "instrument", "timeframe", "timestamp"),
    )

    id: Mapped[int] = mapped_column(Integer, primary_key=True, autoincrement=True)
    instrument: Mapped[str] = mapped_column(String(20), nullable=False, index=True)
    timeframe: Mapped[str] = mapped_column(String(10), nullable=False, index=True)
    timestamp: Mapped[int] = mapped_column(BigInteger, nullable=False, index=True)
    open: Mapped[float] = mapped_column(Float, nullable=False)
    high: Mapped[float] = mapped_column(Float, nullable=False)
    low: Mapped[float] = mapped_column(Float, nullable=False)
    close: Mapped[float] = mapped_column(Float, nullable=False)
    volume: Mapped[float] = mapped_column(Float, default=0.0, nullable=False)
    source: Mapped[str] = mapped_column(String(32), default="simulation", nullable=False)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utc_now)


class ModelRegistryModel(Base):
    __tablename__ = "model_registry"

    model_id: Mapped[str] = mapped_column(String(64), primary_key=True)
    instrument: Mapped[str] = mapped_column(String(20), nullable=False, index=True)
    timeframe: Mapped[str] = mapped_column(String(10), nullable=False, index=True)
    algorithm: Mapped[str] = mapped_column(String(64), nullable=False)
    status: Mapped[str] = mapped_column(String(24), default="CANDIDATE", nullable=False, index=True)
    train_samples: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    validation_samples: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    test_samples: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    out_of_sample_accuracy: Mapped[float] = mapped_column(Float, default=0.0, nullable=False)
    brier_score: Mapped[float] = mapped_column(Float, default=1.0, nullable=False)
    log_loss: Mapped[float] = mapped_column(Float, default=1.0, nullable=False)
    ece: Mapped[float] = mapped_column(Float, default=1.0, nullable=False)
    simulated_trades: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    simulated_win_rate: Mapped[float] = mapped_column(Float, default=0.0, nullable=False)
    simulated_net_pnl: Mapped[float] = mapped_column(Float, default=0.0, nullable=False)
    artifact_filename: Mapped[str] = mapped_column(String(128), nullable=False)
    validation_notes: Mapped[str] = mapped_column(String(512), default="", nullable=False)
    dataset_version: Mapped[str] = mapped_column(String(64), default="ds_v2_unknown", nullable=False)
    feature_count: Mapped[int] = mapped_column(Integer, default=17, nullable=False)
    baseline_stats_json: Mapped[str] = mapped_column(Text, default="{}", nullable=False)
    drift_status: Mapped[str] = mapped_column(String(24), default="HEALTHY", nullable=False)
    drift_score: Mapped[float] = mapped_column(Float, default=0.0, nullable=False)
    live_settled_trades: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    live_win_rate: Mapped[float] = mapped_column(Float, default=0.0, nullable=False)
    drift_notes: Mapped[str] = mapped_column(String(512), default="", nullable=False)
    last_drift_checked_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)
    rolled_back_from_model_id: Mapped[str | None] = mapped_column(String(64), nullable=True)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utc_now)
    promoted_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)


class HistoryMappingEvidenceModel(Base):
    """Append-only audit snapshot for reviewed broker history mappings."""

    __tablename__ = "history_mapping_evidence"

    evidence_id: Mapped[str] = mapped_column(String(64), primary_key=True)
    evidence_sha256: Mapped[str] = mapped_column(String(64), unique=True, index=True, nullable=False)
    schema_profile_json: Mapped[str] = mapped_column(Text, nullable=False)
    mapping_json: Mapped[str] = mapped_column(Text, nullable=False)
    evidence_json: Mapped[str] = mapped_column(Text, nullable=False)
    reviewer: Mapped[str] = mapped_column(String(128), nullable=False)
    approved: Mapped[bool] = mapped_column(Boolean, default=False, nullable=False)
    source_version: Mapped[str] = mapped_column(String(128), nullable=False)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utc_now, nullable=False)


class HistoryReconciliationAuditModel(Base):
    """Append-only local audit record for one broker-history reconciliation result."""

    __tablename__ = "history_reconciliation_audits"

    audit_id: Mapped[str] = mapped_column(String(64), primary_key=True)
    batch_id: Mapped[str] = mapped_column(String(64), index=True, nullable=False)
    result_sha256: Mapped[str] = mapped_column(String(64), unique=True, index=True, nullable=False)
    local_order_id: Mapped[str | None] = mapped_column(String(64), index=True, nullable=True)
    broker_order_id: Mapped[str | None] = mapped_column(String(64), index=True, nullable=True)
    status: Mapped[str] = mapped_column(String(40), index=True, nullable=False)
    identity_matched: Mapped[bool] = mapped_column(Boolean, default=False, nullable=False)
    instrument_matched: Mapped[bool] = mapped_column(Boolean, default=False, nullable=False)
    expiry_matched: Mapped[bool | None] = mapped_column(Boolean, nullable=True)
    learning_eligible: Mapped[bool] = mapped_column(Boolean, default=False, nullable=False)
    reason: Mapped[str] = mapped_column(String(512), nullable=False)
    evidence_id: Mapped[str | None] = mapped_column(String(64), nullable=True)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utc_now, nullable=False)


class PracticeHistorySyncJobModel(Base):
    """Persistent local queue entry for bounded Practice history synchronization."""

    __tablename__ = "practice_history_sync_jobs"

    job_id: Mapped[str] = mapped_column(String(64), primary_key=True)
    evidence_id: Mapped[str] = mapped_column(String(64), nullable=False)
    instrument_filter: Mapped[str | None] = mapped_column(String(20), nullable=True)
    page_limit: Mapped[int] = mapped_column(Integer, nullable=False)
    max_pages: Mapped[int] = mapped_column(Integer, nullable=False)
    status: Mapped[str] = mapped_column(String(24), nullable=False, default="QUEUED", index=True)
    attempts: Mapped[int] = mapped_column(Integer, nullable=False, default=0)
    max_attempts: Mapped[int] = mapped_column(Integer, nullable=False, default=3)
    last_error: Mapped[str] = mapped_column(String(256), nullable=False, default="")
    next_attempt_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)
    worker_id: Mapped[str | None] = mapped_column(String(64), nullable=True, index=True)
    lease_expires_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True, index=True)
    heartbeat_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)
    result_json: Mapped[str] = mapped_column(Text, nullable=False, default="{}")
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utc_now, nullable=False)
    started_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)
    completed_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)
    updated_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utc_now, onupdate=utc_now, nullable=False)


class PracticeHistorySyncQueueLockModel(Base):
    """Singleton write mutex serializing sync-job enqueue conflict checks."""

    __tablename__ = "practice_history_sync_queue_lock"

    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    lock_version: Mapped[int] = mapped_column(Integer, nullable=False, default=0)


class PracticeHistorySyncStateModel(Base):
    """Local checkpoint for incremental, read-only Practice history scans."""

    __tablename__ = "practice_history_sync_states"

    sync_key: Mapped[str] = mapped_column(String(128), primary_key=True)
    account_type: Mapped[str] = mapped_column(String(20), nullable=False, default="PRACTICE")
    instrument_filter: Mapped[str | None] = mapped_column(String(20), nullable=True)
    page_limit: Mapped[int] = mapped_column(Integer, nullable=False)
    recent_broker_ids_json: Mapped[str] = mapped_column(Text, nullable=False, default="[]")
    last_capture_id: Mapped[str | None] = mapped_column(String(64), nullable=True)
    last_payload_sha256: Mapped[str | None] = mapped_column(String(64), nullable=True)
    last_completed_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)
    updated_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utc_now, onupdate=utc_now, nullable=False)


class PracticeHistoryCaptureModel(Base):
    """Local-only immutable snapshot of a raw Practice history response."""

    __tablename__ = "practice_history_captures"

    capture_id: Mapped[str] = mapped_column(String(64), primary_key=True)
    payload_sha256: Mapped[str] = mapped_column(String(64), index=True, nullable=False)
    connector: Mapped[str] = mapped_column(String(40), nullable=False)
    account_type: Mapped[str] = mapped_column(String(20), nullable=False)
    requested_limit: Mapped[int] = mapped_column(Integer, nullable=False)
    requested_offset: Mapped[int] = mapped_column(Integer, nullable=False)
    instrument_filter: Mapped[str | None] = mapped_column(String(20), nullable=True)
    record_count: Mapped[int] = mapped_column(Integer, nullable=False)
    raw_payload_json: Mapped[str] = mapped_column(Text, nullable=False)
    schema_profile_json: Mapped[str] = mapped_column(Text, nullable=False)
    schema_verified: Mapped[bool] = mapped_column(Boolean, default=False, nullable=False)
    expiry_confirmation_available: Mapped[bool] = mapped_column(Boolean, default=False, nullable=False)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utc_now, nullable=False)
