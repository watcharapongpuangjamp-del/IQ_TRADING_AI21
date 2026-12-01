import json
import asyncio
import csv
import io
from contextlib import asynccontextmanager
from datetime import datetime, timedelta, timezone
import hmac
import re
import time
from uuid import uuid4
from typing import Dict, List

from dataclasses import asdict, replace
from pathlib import Path
from fastapi import Depends, FastAPI, HTTPException, Query, WebSocket, WebSocketDisconnect, status
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import Response
from sqlalchemy import or_, select, update
from sqlalchemy.orm import Session

from app.config import Settings, get_settings
from app.connectors.http_broker import HttpBrokerConnector
from app.connectors.cripsy_native import CripsyPracticeConnector
from app.connectors.iqoption_broker import (
    IQOptionAuthError,
    IQOptionBrokerConnector,
    TwoFactorRequiredError,
)
from app.connectors.simulation import INSTRUMENT_SPECS, SimulationConnector
from app.database import SessionLocal, engine, ensure_schema_migrations, get_db
from app.engines.backtest_engine import WalkForwardBacktestEngine
from app.engines.diagnostics_engine import LiveReadinessEvaluator, SystemDiagnosticsEngine
from app.engines.iqair_client import IQAirClient
from app.engines.execution_engine import (
    ExecutionAuthorizationError,
    ExecutionConnectorError,
    ExecutionModeController,
    ExecutionValidationError,
    TradeExecutionEngine,
)
from app.engines.learning_engine import LearningEvaluationEngine
from app.engines.market_intelligence import MarketIntelligenceEngine
from app.engines.multi_timeframe import MultiTimeframeEngine
from app.engines.replay_engine import SimulatorReplayEngine
from app.engines.signal_engine import AISignalEngine
from app.engines.strategy_engine import StrategySelectionEngine
from app.engines.technical_analysis import TechnicalAnalysisEngine
from app.ml.inference import MLSignalInferenceService
from app.ml.registry import ModelRegistryService
from app.ml.trainer import ModelTrainer, ValidationGatePolicy
from app.models import ModelRegistryModel, OrderRecordModel, RiskPolicyModel, TradingStateModel
from app.repositories.historical_candles import HistoricalCandleRepository
from app.connectors.history_reconciliation_inspector import build_capture_reconciliation
from app.connectors.history_workflow_orchestrator import build_history_workflow_report
from app.connectors.history_pagination import audit_history_pages
from app.connectors.history_incremental_sync import build_incremental_sync_plan, save_incremental_sync_checkpoint
from app.repositories.history_mapping_evidence import save_mapping_evidence
from app.repositories.history_reconciliation_audit import list_reconciliation_results, save_reconciliation_results
from app.repositories.practice_history_capture import (
    get_practice_history_capture,
    list_practice_history_captures,
    save_practice_history_capture,
)
from app.schemas import (
    BacktestRunRequest,
    BrokerAssetSchema,
    BrokerAssetStatusSchema,
    BrokerPayoutSchema,
    BrokerTickSchema,
    BacktestRunResponse,
    BrokerDryRunRequest,
    BrokerDryRunResponse,
    CandleHistoryIngestRequest,
    CandleHistoryIngestResponse,
    CandleSchema,
    DataQualityReportSchema,
    ExecutionMode,
    HealthResponse,
    IQAirResponse,
    LiveReadinessResponse,
    MarketIntelligenceResponse,
    ModeSwitchRequest,
    ModelDriftCheckResponse,
    ModelRegistryItemResponse,
    MultiTimeframeReportSchema,
    OrderLifecycleEventResponse,
    OrderSubmitRequest,
    OrderSubmitResponse,
    PracticeLoginRequest,
    PracticeBalanceResponse,
    PracticeSessionResponse,
    PromoteModelRequest,
    ReconcileSummaryResponse,
    ReplayEvaluationResponse,
    ReplayStartRequest,
    ReplayStateResponse,
    ReplayStepRequest,
    RiskPolicySchema,
    RollbackModelRequest,
    SelectStrategyRequest,
    SignalResponse,
    StrategyParameters,
    StrategySelectionReportSchema,
    SystemDiagnosticsResponse,
    TradingPerformanceResponse,
    TradingStateResponse,
    TrainModelRequest,
)
from app.security import verify_bearer_token

INSTRUMENT_PATTERN = re.compile(r"^[A-Za-z0-9/_-]{3,20}$")
TIMEFRAME_PATTERN = re.compile(r"^(1m|5m|15m)$")


def seed_initial_records(db: Session) -> None:
    if db.get(TradingStateModel, 1) is None:
        db.add(TradingStateModel(id=1, execution_mode=ExecutionMode.SIMULATION.value, simulation_balance=10000.0))
    if db.get(RiskPolicyModel, 1) is None:
        db.add(RiskPolicyModel(id=1))
    db.commit()


def create_app(custom_settings: Settings | None = None) -> FastAPI:
    settings = custom_settings or get_settings()
    adapter_type = settings.broker_adapter.strip().lower()
    if adapter_type == "http":
        connector = HttpBrokerConnector(
            base_url=settings.broker_base_url,
            api_token=settings.broker_api_token,
            timeout_seconds=settings.broker_timeout_seconds,
            allow_live=settings.allow_live_trading,
        )
    elif adapter_type == "iqoption":
        connector = IQOptionBrokerConnector(
            email=settings.iqoption_email,
            password=settings.iqoption_password,
            balance_mode="PRACTICE",
            initial_balance=0.0,
        )
    elif adapter_type == "cripsy":
        connector = CripsyPracticeConnector(
            email=settings.iqoption_email,
            password=settings.iqoption_password,
            timeout_seconds=settings.broker_timeout_seconds,
        )
    else:
        connector = SimulationConnector(initial_balance=10000.0)
    strategy_engine = StrategySelectionEngine()
    replay_engine = SimulatorReplayEngine()
    artifacts_dir = Path(settings.model_artifacts_dir)
    ml_inference = MLSignalInferenceService(artifacts_dir=artifacts_dir)
    execution_engine = TradeExecutionEngine(
        connector=connector,
        allow_live_trading=settings.allow_live_trading,
    )

    @asynccontextmanager
    async def lifespan(_app: FastAPI):
        ensure_schema_migrations(engine)
        if settings.broker_adapter.strip().lower() in ("http", "iqoption", "cripsy"):
            try:
                await connector.connect()
            except Exception:
                pass
        db = SessionLocal()
        try:
            seed_initial_records(db)
            from app.models import PracticeHistorySyncJobModel
            # Do not reset RUNNING jobs on startup: another API process may own them.
        finally:
            db.close()

        worker_id = uuid4().hex
        lease_seconds = 90
        heartbeat_seconds = 20

        async def renew_job_lease(job_id: str):
            while True:
                await asyncio.sleep(heartbeat_seconds)
                heartbeat_db = SessionLocal()
                try:
                    from app.models import PracticeHistorySyncJobModel
                    now = datetime.now(timezone.utc)
                    renewed = heartbeat_db.execute(
                        update(PracticeHistorySyncJobModel)
                        .where(
                            PracticeHistorySyncJobModel.job_id == job_id,
                            PracticeHistorySyncJobModel.status == "RUNNING",
                            PracticeHistorySyncJobModel.worker_id == worker_id,
                        )
                        .values(heartbeat_at=now, lease_expires_at=now + timedelta(seconds=lease_seconds), updated_at=now)
                    )
                    heartbeat_db.commit()
                    if renewed.rowcount != 1:
                        return
                except Exception:
                    heartbeat_db.rollback()
                    return
                finally:
                    heartbeat_db.close()

        async def sync_job_worker():
            while True:
                db = SessionLocal()
                job = None
                try:
                    from app.models import PracticeHistorySyncJobModel
                    now = datetime.now(timezone.utc)
                    # Expired jobs that exhausted their retry budget fail closed.
                    db.execute(
                        update(PracticeHistorySyncJobModel)
                        .where(
                            PracticeHistorySyncJobModel.status == "RUNNING",
                            PracticeHistorySyncJobModel.lease_expires_at.is_not(None),
                            PracticeHistorySyncJobModel.lease_expires_at <= now,
                            PracticeHistorySyncJobModel.attempts >= PracticeHistorySyncJobModel.max_attempts,
                        )
                        .values(
                            status="FAILED",
                            last_error="LEASE_EXPIRED_MAX_ATTEMPTS",
                            worker_id=None,
                            lease_expires_at=None,
                            heartbeat_at=None,
                            completed_at=now,
                            updated_at=now,
                        )
                    )
                    db.commit()
                    job = db.scalar(
                        select(PracticeHistorySyncJobModel)
                        .where(
                            or_(
                                (
                                    (PracticeHistorySyncJobModel.status == "QUEUED")
                                    & or_(
                                        PracticeHistorySyncJobModel.next_attempt_at.is_(None),
                                        PracticeHistorySyncJobModel.next_attempt_at <= now,
                                    )
                                ),
                                (
                                    (PracticeHistorySyncJobModel.status == "RUNNING")
                                    & PracticeHistorySyncJobModel.lease_expires_at.is_not(None)
                                    & (PracticeHistorySyncJobModel.lease_expires_at <= now)
                                ),
                            )
                        )
                        .order_by(PracticeHistorySyncJobModel.created_at.asc())
                        .limit(1)
                    )
                    if job is not None:
                        claim_time = datetime.now(timezone.utc)
                        eligible = or_(
                            (
                                (PracticeHistorySyncJobModel.status == "QUEUED")
                                & or_(
                                    PracticeHistorySyncJobModel.next_attempt_at.is_(None),
                                    PracticeHistorySyncJobModel.next_attempt_at <= claim_time,
                                )
                            ),
                            (
                                (PracticeHistorySyncJobModel.status == "RUNNING")
                                & PracticeHistorySyncJobModel.lease_expires_at.is_not(None)
                                & (PracticeHistorySyncJobModel.lease_expires_at <= claim_time)
                            ),
                        )
                        claimed = db.execute(
                            update(PracticeHistorySyncJobModel)
                            .where(PracticeHistorySyncJobModel.job_id == job.job_id, eligible)
                            .values(
                                status="RUNNING",
                                worker_id=worker_id,
                                heartbeat_at=claim_time,
                                lease_expires_at=claim_time + timedelta(seconds=lease_seconds),
                                attempts=PracticeHistorySyncJobModel.attempts + 1,
                                started_at=claim_time,
                                updated_at=claim_time,
                            )
                            .execution_options(synchronize_session=False)
                        )
                        db.commit()
                        if claimed.rowcount != 1:
                            job = None
                            await asyncio.sleep(1)
                            continue
                        db.refresh(job)
                        heartbeat_task = asyncio.create_task(renew_job_lease(job.job_id))
                        try:
                            result = await run_practice_history_sync(
                                evidence_id=job.evidence_id,
                                page_limit=job.page_limit,
                                max_pages=job.max_pages,
                                instrument=job.instrument_filter,
                                db=db,
                            )
                            # A worker whose lease was replaced must never finalize a job
                            # now owned by another process.
                            db.refresh(job)
                            if job.status != "RUNNING" or job.worker_id != worker_id:
                                db.rollback()
                                continue
                            job.result_json = json.dumps(result, ensure_ascii=False, default=str)
                            result_status = str(result.get("status", ""))
                            if result_status == "SYNC_COMPLETE_READ_ONLY":
                                job.status = "COMPLETED"
                                job.last_error = ""
                                job.next_attempt_at = None
                            elif result_status == "SYNC_INTERRUPTED" and job.attempts < job.max_attempts:
                                job.status = "QUEUED"
                                job.last_error = str(result.get("reason") or "SYNC_INTERRUPTED")[:256]
                                delay_seconds = min(300, 5 * (2 ** max(0, job.attempts - 1)))
                                job.next_attempt_at = datetime.now(timezone.utc) + timedelta(seconds=delay_seconds)
                            else:
                                job.status = "FAILED"
                                job.last_error = str(result.get("reason") or result_status or "SYNC_NOT_COMPLETED")[:256]
                                job.next_attempt_at = None
                            if job.status in {"COMPLETED", "FAILED"}:
                                job.completed_at = datetime.now(timezone.utc)
                            job.worker_id = None
                            job.lease_expires_at = None
                            job.heartbeat_at = None
                            job.updated_at = datetime.now(timezone.utc)
                            db.commit()
                        except Exception as exc:
                            db.rollback()
                            job = db.get(PracticeHistorySyncJobModel, job.job_id)
                            if job is not None and job.status == "RUNNING" and job.worker_id == worker_id:
                                job.last_error = type(exc).__name__[:256]
                                job.status = "QUEUED" if job.attempts < job.max_attempts else "FAILED"
                                if job.status == "QUEUED":
                                    delay_seconds = min(300, 5 * (2 ** max(0, job.attempts - 1)))
                                    job.next_attempt_at = datetime.now(timezone.utc) + timedelta(seconds=delay_seconds)
                                else:
                                    job.next_attempt_at = None
                                    job.completed_at = datetime.now(timezone.utc)
                                job.worker_id = None
                                job.lease_expires_at = None
                                job.heartbeat_at = None
                                job.updated_at = datetime.now(timezone.utc)
                                db.commit()
                        finally:
                            heartbeat_task.cancel()
                            try:
                                await heartbeat_task
                            except asyncio.CancelledError:
                                pass
                except Exception:
                    db.rollback()
                finally:
                    db.close()
                await asyncio.sleep(2 if job is not None else 3)

        worker_task = asyncio.create_task(sync_job_worker())
        try:
            yield
        finally:
            worker_task.cancel()
            try:
                await worker_task
            except asyncio.CancelledError:
                pass
            if settings.broker_adapter.strip().lower() in ("http", "iqoption", "cripsy"):
                try:
                    await connector.disconnect()
                except Exception:
                    pass

    application = FastAPI(
        title=settings.app_name,
        version="10.0.0",
        description="IQ Trading AI Hybrid FastAPI Backend (Practice Auth, ML Inference & Broker Contract)",
        lifespan=lifespan,
    )

    application.state.settings = settings
    application.state.connector = connector
    application.state.strategy_engine = strategy_engine
    application.state.replay_engine = replay_engine
    application.state.ml_inference = ml_inference
    application.state.execution_engine = execution_engine
    application.state.practice_authenticated = (
        isinstance(connector, (IQOptionBrokerConnector, CripsyPracticeConnector)) and connector.connected
    )
    application.state.practice_email_masked = (
        connector.email_masked if isinstance(connector, IQOptionBrokerConnector) else "practice@local"
    )
    if custom_settings is not None:
        application.dependency_overrides[get_settings] = lambda: custom_settings

    origins = [origin.strip() for origin in settings.allowed_origins.split(",") if origin.strip() and origin.strip() != "*"]
    if origins:
        application.add_middleware(
            CORSMiddleware,
            allow_origins=origins,
            allow_credentials=False,
            allow_methods=["GET", "POST", "PUT"],
            allow_headers=["Authorization", "Content-Type"],
        )

    @application.get("/api/v1/health", response_model=HealthResponse, tags=["System"])
    async def get_health(db: Session = Depends(get_db)) -> HealthResponse:
        state = TradeExecutionEngine.get_or_create_state(db)
        mode = ExecutionMode(state.execution_mode)
        return HealthResponse(
            status="ok",
            connector=connector.name,
            capabilities=connector.get_capabilities(),
            live_authorized=bool(connector.live_authorized and settings.allow_live_trading),
            execution_mode=mode,
        )

    @application.get(
        "/api/v1/account/balance",
        response_model=PracticeBalanceResponse,
        dependencies=[Depends(verify_bearer_token)],
        tags=["Account"],
    )
    async def get_account_balance() -> PracticeBalanceResponse:
        if not isinstance(connector, CripsyPracticeConnector):
            raise HTTPException(
                status_code=status.HTTP_409_CONFLICT,
                detail="Practice balance snapshot is only available for the Cripsy native connector.",
            )
        try:
            snapshot = await connector.get_balance_snapshot()
            return PracticeBalanceResponse(**snapshot)
        except (ConnectionError, PermissionError) as exc:
            raise HTTPException(status_code=status.HTTP_503_SERVICE_UNAVAILABLE, detail=str(exc)) from exc
        except (TypeError, ValueError, KeyError) as exc:
            raise HTTPException(status_code=status.HTTP_502_BAD_GATEWAY, detail="Cripsy returned invalid Practice balance metadata.") from exc

    def require_cripsy_market_connector() -> CripsyPracticeConnector:
        if not isinstance(connector, CripsyPracticeConnector):
            raise HTTPException(
                status_code=status.HTTP_409_CONFLICT,
                detail="Broker market catalog is only available for the Cripsy native connector.",
            )
        if not connector.connected:
            raise HTTPException(status_code=status.HTTP_503_SERVICE_UNAVAILABLE, detail="Cripsy Practice session is disconnected.")
        return connector

    @application.get(
        "/api/v1/market/closed-position-history",
        dependencies=[Depends(verify_bearer_token)],
        tags=["Market Data", "Execution"],
    )
    async def get_closed_position_history(
        limit: int = Query(default=50, ge=1, le=100),
        offset: int = Query(default=0, ge=0, le=10000),
        instrument: str | None = Query(default=None, min_length=3, max_length=20),
    ) -> Dict[str, object]:
        """Read-only Cripsy Practice closed-position history for schema discovery."""
        if instrument and not INSTRUMENT_PATTERN.match(instrument):
            raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail="Invalid instrument format.")
        active = require_cripsy_market_connector()
        try:
            return await active.get_closed_position_history(limit, offset, instrument)
        except ValueError as exc:
            raise HTTPException(status_code=status.HTTP_422_UNPROCESSABLE_ENTITY, detail=str(exc)) from exc
        except (ConnectionError, PermissionError) as exc:
            raise HTTPException(status_code=status.HTTP_503_SERVICE_UNAVAILABLE, detail=str(exc)) from exc
        except Exception as exc:
            raise HTTPException(status_code=status.HTTP_502_BAD_GATEWAY, detail="Cripsy closed-position history query failed.") from exc

    @application.post(
        "/api/v1/market/closed-position-history/captures",
        dependencies=[Depends(verify_bearer_token)],
        tags=["Market Data", "History Audit"],
    )
    async def capture_closed_position_history(
        limit: int = Query(default=50, ge=1, le=100),
        offset: int = Query(default=0, ge=0, le=10000),
        instrument: str | None = Query(default=None, min_length=3, max_length=20),
        db: Session = Depends(get_db),
    ) -> Dict[str, object]:
        """Capture an immutable local snapshot of Cripsy Practice history."""
        if instrument and not INSTRUMENT_PATTERN.match(instrument):
            raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail="Invalid instrument format.")
        active = require_cripsy_market_connector()
        try:
            response = await active.get_closed_position_history(limit, offset, instrument)
            row, created = save_practice_history_capture(
                db, response=response, limit=limit, offset=offset, instrument=instrument
            )
            return {
                "capture_id": row.capture_id,
                "payload_sha256": row.payload_sha256,
                "record_count": row.record_count,
                "created": created,
                "account_type": row.account_type,
                "schema_verified": row.schema_verified,
                "expiry_confirmation_available": row.expiry_confirmation_available,
                "created_at": row.created_at.isoformat(),
                "read_only": True,
            }
        except ValueError as exc:
            raise HTTPException(status_code=status.HTTP_422_UNPROCESSABLE_ENTITY, detail=str(exc)) from exc
        except PermissionError as exc:
            raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail=str(exc)) from exc
        except (ConnectionError,) as exc:
            raise HTTPException(status_code=status.HTTP_503_SERVICE_UNAVAILABLE, detail=str(exc)) from exc
        except Exception as exc:
            raise HTTPException(status_code=status.HTTP_502_BAD_GATEWAY, detail="Practice history capture failed.") from exc

    @application.get(
        "/api/v1/market/closed-position-history/captures",
        dependencies=[Depends(verify_bearer_token)],
        tags=["Market Data", "History Audit"],
    )
    async def list_closed_position_history_captures(
        limit: int = Query(default=50, ge=1, le=200),
        db: Session = Depends(get_db),
    ) -> List[Dict[str, object]]:
        rows = list_practice_history_captures(db, limit)
        return [{
            "capture_id": row.capture_id,
            "payload_sha256": row.payload_sha256,
            "record_count": row.record_count,
            "account_type": row.account_type,
            "schema_verified": row.schema_verified,
            "expiry_confirmation_available": row.expiry_confirmation_available,
            "created_at": row.created_at.isoformat(),
        } for row in rows]

    @application.get(
        "/api/v1/market/closed-position-history/captures/{capture_id}/inspect",
        dependencies=[Depends(verify_bearer_token)],
        tags=["Market Data", "History Audit"],
    )
    async def inspect_closed_position_history_capture(
        capture_id: str,
        db: Session = Depends(get_db),
    ) -> Dict[str, object]:
        """Return structural metadata only; do not infer broker field semantics."""
        row = get_practice_history_capture(db, capture_id)
        if row is None:
            raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="History capture not found.")
        profile = json.loads(row.schema_profile_json)
        raw_records = json.loads(row.raw_payload_json)
        return {
            "capture_id": row.capture_id,
            "payload_sha256": row.payload_sha256,
            "account_type": row.account_type,
            "record_count": row.record_count,
            "fields": profile.get("fields", []),
            "candidate_identifier_fields": profile.get("candidate_identifier_fields", []),
            "candidate_open_time_fields": profile.get("candidate_open_time_fields", []),
            "candidate_expiry_fields": profile.get("candidate_expiry_fields", []),
            "candidate_settlement_fields": profile.get("candidate_settlement_fields", []),
            "schema_verified": False,
            "expiry_confirmation_available": False,
            "raw_record_container": "array" if isinstance(raw_records, list) else "object",
            "notice": "Field candidates are heuristic only; values and broker semantics require independent review.",
        }

    @application.get(
        "/api/v1/market/closed-position-history/captures/{capture_id}/export",
        dependencies=[Depends(verify_bearer_token)],
        tags=["Market Data", "History Audit"],
    )
    async def export_closed_position_history_capture(
        capture_id: str,
        format: str = Query(default="json", pattern="^(json|csv)$"),
        db: Session = Depends(get_db),
    ) -> Response:
        """Export captured records without normalizing or altering broker values."""
        row = get_practice_history_capture(db, capture_id)
        if row is None:
            raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="History capture not found.")
        records = json.loads(row.raw_payload_json)
        rows = records if isinstance(records, list) else [records]
        if format == "json":
            payload = json.dumps({
                "capture_id": row.capture_id,
                "payload_sha256": row.payload_sha256,
                "account_type": row.account_type,
                "records": records,
                "schema_profile": json.loads(row.schema_profile_json),
                "schema_verified": False,
            }, ensure_ascii=False, indent=2)
            return Response(
                content=payload,
                media_type="application/json",
                headers={"Content-Disposition": f'attachment; filename="{capture_id}.json"'},
            )
        output = io.StringIO(newline="")
        fieldnames = sorted({str(key) for item in rows if isinstance(item, dict) for key in item.keys()})
        if not fieldnames:
            fieldnames = ["raw_record_json"]
        writer = csv.DictWriter(output, fieldnames=fieldnames, extrasaction="ignore")
        writer.writeheader()
        for item in rows:
            if isinstance(item, dict):
                writer.writerow({
                    key: (json.dumps(value, ensure_ascii=False) if isinstance(value, (dict, list)) else value)
                    for key, value in item.items()
                })
            else:
                writer.writerow({"raw_record_json": json.dumps(item, ensure_ascii=False)})
        return Response(
            content="\\ufeff" + output.getvalue(),
            media_type="text/csv; charset=utf-8",
            headers={"Content-Disposition": f'attachment; filename="{capture_id}.csv"'},
        )

    @application.get(
        "/api/v1/market/closed-position-history/captures/{capture_id}",
        dependencies=[Depends(verify_bearer_token)],
        tags=["Market Data", "History Audit"],
    )
    async def get_closed_position_history_capture(
        capture_id: str,
        db: Session = Depends(get_db),
    ) -> Dict[str, object]:
        row = get_practice_history_capture(db, capture_id)
        if row is None:
            raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="History capture not found.")
        return {
            "capture_id": row.capture_id,
            "payload_sha256": row.payload_sha256,
            "record_count": row.record_count,
            "account_type": row.account_type,
            "requested_limit": row.requested_limit,
            "requested_offset": row.requested_offset,
            "instrument_filter": row.instrument_filter,
            "raw_records": json.loads(row.raw_payload_json),
            "schema_profile": json.loads(row.schema_profile_json),
            "schema_verified": row.schema_verified,
            "expiry_confirmation_available": row.expiry_confirmation_available,
            "created_at": row.created_at.isoformat(),
            "read_only": True,
        }

    @application.post(
        "/api/v1/market/closed-position-history/captures/{capture_id}/workflow",
        dependencies=[Depends(verify_bearer_token)],
        tags=["Market Data", "History Audit"],
    )
    async def run_practice_history_workflow(
        capture_id: str,
        evidence_id: str = Query(..., min_length=8, max_length=64),
        db: Session = Depends(get_db),
    ) -> Dict[str, object]:
        """Run staged local Practice-history checks and persist the reconciliation audit."""
        capture = get_practice_history_capture(db, capture_id)
        if capture is None:
            raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="History capture not found.")
        from app.models import HistoryMappingEvidenceModel
        snapshot = db.get(HistoryMappingEvidenceModel, evidence_id)
        if snapshot is None:
            raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Mapping evidence snapshot not found.")
        local_orders = db.query(OrderRecordModel).filter(OrderRecordModel.mode == "PRACTICE").all()
        reconciliation = build_capture_reconciliation(
            capture=capture, evidence_snapshot=snapshot, local_orders=local_orders
        )
        workflow = build_history_workflow_report(reconciliation)
        if reconciliation["status"] == "COMPLETED_READ_ONLY":
            from app.connectors.history_reconciliation import ReconciliationResult
            audit_results = [
                ReconciliationResult(
                    local_order_id=item["local_order_id"],
                    broker_order_id=item["broker_order_id"],
                    status=item["status"],
                    identity_matched=item["identity_matched"],
                    instrument_matched=item["instrument_matched"],
                    expiry_matched=item["expiry_matched"],
                    learning_eligible=False,
                    reason=item["reason"],
                )
                for item in reconciliation["results"]
            ]
            saved = save_reconciliation_results(
                db, batch_id=reconciliation["batch_id"], results=audit_results, evidence_id=evidence_id
            )
            workflow["audit_count"] = len(saved)
            workflow["stages"][-2]["status"] = "PERSISTED"
        else:
            workflow["audit_count"] = 0
            workflow["stages"][-2]["status"] = "SKIPPED"
        workflow["reconciliation"] = reconciliation
        return workflow

    @application.post(
        "/api/v1/market/closed-position-history/pagination-audit",
        dependencies=[Depends(verify_bearer_token)],
        tags=["Market Data", "History Audit"],
    )
    async def audit_practice_history_pagination(
        payload: Dict[str, object],
        evidence_id: str = Query(..., min_length=8, max_length=64),
        db: Session = Depends(get_db),
    ) -> Dict[str, object]:
        """Audit a selected set of locally captured pages; never contacts broker."""
        capture_ids = payload.get("capture_ids")
        if not isinstance(capture_ids, list) or not capture_ids or len(capture_ids) > 200:
            raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail="capture_ids must contain 1 to 200 IDs.")
        if any(not isinstance(value, str) or not value.strip() for value in capture_ids):
            raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail="Every capture ID must be a non-empty string.")
        if len(set(capture_ids)) != len(capture_ids):
            raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail="Duplicate capture IDs are not allowed.")
        from app.models import HistoryMappingEvidenceModel
        evidence_snapshot = db.get(HistoryMappingEvidenceModel, evidence_id)
        if evidence_snapshot is None:
            raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Mapping evidence snapshot not found.")
        if not evidence_snapshot.approved:
            raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail="Mapping evidence is not approved.")
        try:
            evidence_profile = json.loads(evidence_snapshot.schema_profile_json)
            mapping_data = json.loads(evidence_snapshot.mapping_json)
            evidence_data = json.loads(evidence_snapshot.evidence_json)
            digest_input = json.dumps({
                "schema_profile": evidence_profile,
                "mapping": mapping_data,
                "evidence": evidence_data.get("items", []),
                "reviewer": evidence_data.get("reviewer", ""),
                "approved": bool(evidence_data.get("approved", False)),
                "source_version": evidence_data.get("source_version", ""),
            }, sort_keys=True, separators=(",", ":"), ensure_ascii=False)
            evidence_digest = __import__("hashlib").sha256(digest_input.encode("utf-8")).hexdigest()
            if evidence_digest != evidence_snapshot.evidence_sha256 or evidence_data.get("approved") is not True:
                raise ValueError("Evidence integrity or approval state mismatch.")
            from app.connectors.history_mapping import HistoryFieldMapping
            from app.connectors.history_mapping_review import FieldEvidence, review_history_mapping
            reviewed_mapping = HistoryFieldMapping(**mapping_data)
            reviewed_evidence = [FieldEvidence(**item) for item in evidence_data.get("items", [])]
            mapping_review = review_history_mapping(reviewed_mapping, reviewed_evidence, evidence_profile)
            if not mapping_review.accepted:
                raise ValueError("Mapping review is not accepted.")
            broker_id_path = reviewed_mapping.order_id
            if not isinstance(broker_id_path, str) or not broker_id_path.strip():
                raise ValueError("Broker order ID mapping is missing.")
        except (TypeError, ValueError, KeyError, json.JSONDecodeError):
            raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail="Mapping evidence failed integrity checks.")
        captures = []
        for capture_id in capture_ids:
            capture = get_practice_history_capture(db, capture_id)
            if capture is None:
                raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail=f"History capture not found: {capture_id}")
            if json.loads(capture.schema_profile_json) != evidence_profile:
                raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail="Capture schema does not match mapping evidence.")
            captures.append(capture)
        report = audit_history_pages(captures, broker_order_id_path=broker_id_path)
        report["evidence_id"] = evidence_id
        report["capture_ids"] = capture_ids
        return report

    @application.post(
        "/api/v1/market/closed-position-history/sync-jobs",
        dependencies=[Depends(verify_bearer_token)],
        tags=["Market Data", "History Audit"],
    )
    async def enqueue_practice_history_sync(
        evidence_id: str = Query(..., min_length=8, max_length=64),
        page_limit: int = Query(default=50, ge=1, le=100),
        max_pages: int = Query(default=10, ge=1, le=50),
        instrument: str | None = Query(default=None, min_length=3, max_length=20),
        db: Session = Depends(get_db),
    ) -> Dict[str, object]:
        """Persist a bounded Practice sync job for the local background worker."""
        if instrument and not INSTRUMENT_PATTERN.match(instrument):
            raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail="Invalid instrument format.")
        require_cripsy_market_connector()
        from app.models import HistoryMappingEvidenceModel, PracticeHistorySyncJobModel, PracticeHistorySyncQueueLockModel
        evidence = db.get(HistoryMappingEvidenceModel, evidence_id)
        if evidence is None:
            raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Mapping evidence snapshot not found.")
        if not evidence.approved:
            raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail="Mapping evidence is not approved.")
        # Acquire the singleton SQLite write mutex before checking and inserting.
        # This serializes concurrent enqueue requests across API worker processes.
        db.execute(
            update(PracticeHistorySyncQueueLockModel)
            .where(PracticeHistorySyncQueueLockModel.id == 1)
            .values(lock_version=PracticeHistorySyncQueueLockModel.lock_version + 1)
        )
        # An all-instrument job overlaps every instrument-specific job.
        overlap = (
            PracticeHistorySyncJobModel.instrument_filter.is_(None)
            if instrument is None
            else or_(
                PracticeHistorySyncJobModel.instrument_filter == instrument,
                PracticeHistorySyncJobModel.instrument_filter.is_(None),
            )
        )
        pending = db.scalar(select(PracticeHistorySyncJobModel).where(
            PracticeHistorySyncJobModel.status.in_(["QUEUED", "RUNNING"]),
            overlap if instrument is not None else
            PracticeHistorySyncJobModel.job_id.is_not(None),
        ).limit(1))
        if pending is not None:
            raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail="A sync job is already queued or running for this instrument.")
        job_id = f"phsj_{uuid4().hex}"
        job = PracticeHistorySyncJobModel(
            job_id=job_id,
            evidence_id=evidence_id,
            instrument_filter=instrument,
            page_limit=page_limit,
            max_pages=max_pages,
            status="QUEUED",
            attempts=0,
            max_attempts=3,
            last_error="",
            result_json="{}",
            created_at=datetime.now(timezone.utc),
            updated_at=datetime.now(timezone.utc),
        )
        db.add(job)
        db.commit()
        return {
            "job_id": job.job_id,
            "status": job.status,
            "attempts": job.attempts,
            "max_attempts": job.max_attempts,
            "account_type": "PRACTICE",
            "instrument": instrument,
            "read_only": True,
            "learning_eligible": False,
        }

    @application.get(
        "/api/v1/market/closed-position-history/sync-jobs/{job_id}",
        dependencies=[Depends(verify_bearer_token)],
        tags=["Market Data", "History Audit"],
    )
    async def get_practice_history_sync_job(
        job_id: str,
        db: Session = Depends(get_db),
    ) -> Dict[str, object]:
        from app.models import PracticeHistorySyncJobModel
        job = db.get(PracticeHistorySyncJobModel, job_id)
        if job is None:
            raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Sync job not found.")
        try:
            result = json.loads(job.result_json)
        except (TypeError, ValueError):
            result = {}
        return {
            "job_id": job.job_id,
            "status": job.status,
            "attempts": job.attempts,
            "max_attempts": job.max_attempts,
            "last_error": job.last_error,
            "result": result,
            "created_at": job.created_at.isoformat() if job.created_at else None,
            "started_at": job.started_at.isoformat() if job.started_at else None,
            "completed_at": job.completed_at.isoformat() if job.completed_at else None,
            "read_only": True,
            "learning_eligible": False,
        }

    @application.post(
        "/api/v1/market/closed-position-history/sync-run",
        dependencies=[Depends(verify_bearer_token)],
        tags=["Market Data", "History Audit"],
    )
    async def run_practice_history_sync(
        evidence_id: str = Query(..., min_length=8, max_length=64),
        page_limit: int = Query(default=50, ge=1, le=100),
        max_pages: int = Query(default=10, ge=1, le=50),
        instrument: str | None = Query(default=None, min_length=3, max_length=20),
        db: Session = Depends(get_db),
    ) -> Dict[str, object]:
        """Run a bounded, read-only Practice history scan and checkpoint only a clean terminal result."""
        if instrument and not INSTRUMENT_PATTERN.match(instrument):
            raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail="Invalid instrument format.")
        active = require_cripsy_market_connector()
        from app.models import HistoryMappingEvidenceModel
        evidence_snapshot = db.get(HistoryMappingEvidenceModel, evidence_id)
        if evidence_snapshot is None:
            raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Mapping evidence snapshot not found.")
        try:
            evidence_profile = json.loads(evidence_snapshot.schema_profile_json)
            mapping_data = json.loads(evidence_snapshot.mapping_json)
            evidence_data = json.loads(evidence_snapshot.evidence_json)
            digest_input = json.dumps({
                "schema_profile": evidence_profile,
                "mapping": mapping_data,
                "evidence": evidence_data.get("items", []),
                "reviewer": evidence_data.get("reviewer", ""),
                "approved": bool(evidence_data.get("approved", False)),
                "source_version": evidence_data.get("source_version", ""),
            }, sort_keys=True, separators=(",", ":"), ensure_ascii=False)
            evidence_digest = __import__("hashlib").sha256(digest_input.encode("utf-8")).hexdigest()
            if not evidence_snapshot.approved or evidence_data.get("approved") is not True or evidence_digest != evidence_snapshot.evidence_sha256:
                raise ValueError("Evidence approval or digest verification failed.")
            from app.connectors.history_mapping import HistoryFieldMapping
            from app.connectors.history_mapping_review import FieldEvidence, review_history_mapping
            mapping = HistoryFieldMapping(**mapping_data)
            field_evidence = [FieldEvidence(**item) for item in evidence_data.get("items", [])]
            review = review_history_mapping(mapping, field_evidence, evidence_profile)
            if not review.accepted or not mapping.order_id:
                raise ValueError("Mapping review or Broker Order ID mapping is not accepted.")
        except (TypeError, ValueError, KeyError, json.JSONDecodeError):
            raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail="Mapping evidence failed integrity checks.")

        capture_ids: list[str] = []
        page_summaries: list[dict[str, object]] = []
        known_state = db.get(__import__("app.models", fromlist=["PracticeHistorySyncStateModel"]).PracticeHistorySyncStateModel, f"PRACTICE::{instrument or '*'}")
        known_ids = set(json.loads(known_state.recent_broker_ids_json)) if known_state else set()
        observed_ids: list[str] = []
        new_ids: set[str] = set()
        terminal_short_page = False
        interrupted_reason = None

        for page_index in range(max_pages):
            offset = page_index * page_limit
            try:
                response = await active.get_closed_position_history(page_limit, offset, instrument)
                if response.get("account_type") != "PRACTICE" or response.get("read_only") is not True or response.get("history_supported") is not True:
                    raise PermissionError("Broker response is not a verified read-only Practice history payload.")
                if response.get("schema_profile") != evidence_profile:
                    raise ValueError("Broker history schema differs from the approved mapping profile.")
                capture, _created = save_practice_history_capture(
                    db, response=response, limit=page_limit, offset=offset, instrument=instrument
                )
                capture_ids.append(capture.capture_id)
                raw = json.loads(capture.raw_payload_json)
                records = raw if isinstance(raw, list) else [raw]
                page_ids = []
                for record in records:
                    value = record
                    for part in mapping.order_id.split("."):
                        value = value.get(part) if isinstance(value, dict) else None
                    if value is None or not str(value).strip():
                        raise ValueError("A history record is missing its reviewed Broker Order ID.")
                    broker_id = str(value).strip()
                    page_ids.append(broker_id)
                    observed_ids.append(broker_id)
                    if broker_id not in known_ids:
                        new_ids.add(broker_id)
                page_summaries.append({
                    "offset": offset, "capture_id": capture.capture_id,
                    "record_count": len(records), "new_order_ids": sum(1 for value in page_ids if value not in known_ids),
                })
                if len(records) < page_limit:
                    terminal_short_page = True
                    break
            except (ConnectionError, TimeoutError) as exc:
                interrupted_reason = "BROKER_CONNECTION_INTERRUPTED"
                break
            except PermissionError as exc:
                interrupted_reason = "PRACTICE_SESSION_OR_READ_ONLY_CHECK_FAILED"
                break
            except Exception as exc:
                interrupted_reason = "HISTORY_PAGE_CAPTURE_FAILED"
                break

        if not capture_ids:
            return {
                "status": "SYNC_INTERRUPTED" if interrupted_reason else "SYNC_NO_DATA",
                "reason": interrupted_reason or "NO_PAGE_CAPTURED",
                "pages": page_summaries, "capture_ids": [],
                "checkpoint_advanced": False, "read_only": True, "learning_eligible": False,
            }
        captures = [get_practice_history_capture(db, capture_id) for capture_id in capture_ids]
        report = audit_history_pages(captures, broker_order_id_path=mapping.order_id)
        checkpoint_advanced = False
        if terminal_short_page and report["status"] == "PAGINATION_COMPLETE_READ_ONLY":
            terminal_capture = captures[-1]
            try:
                state = save_incremental_sync_checkpoint(
                    db, instrument_filter=instrument, page_limit=page_limit,
                    capture_id=terminal_capture.capture_id,
                    payload_sha256=terminal_capture.payload_sha256,
                    broker_order_ids=list(dict.fromkeys(observed_ids)),
                )
                checkpoint_advanced = True
            except ValueError:
                interrupted_reason = "SYNC_CHECKPOINT_SCOPE_CONFLICT"
        status_value = (
            "SYNC_COMPLETE_READ_ONLY" if checkpoint_advanced
            else "SYNC_INTERRUPTED" if interrupted_reason
            else "SYNC_INCOMPLETE_PAGE_LIMIT_REACHED" if not terminal_short_page
            else "SYNC_REVIEW_REQUIRED"
        )
        return {
            "status": status_value,
            "reason": interrupted_reason,
            "pages": page_summaries,
            "capture_ids": capture_ids,
            "new_broker_order_ids": len(new_ids),
            "known_broker_order_ids": len(known_ids),
            "terminal_short_page_confirmed": terminal_short_page,
            "pagination_audit": report,
            "checkpoint_advanced": checkpoint_advanced,
            "next_scan_starts_at_offset": 0,
            "read_only": True,
            "orders_mutated": False,
            "learning_eligible": False,
        }

    @application.get(
        "/api/v1/market/closed-position-history/sync-plan",
        dependencies=[Depends(verify_bearer_token)],
        tags=["Market Data", "History Audit"],
    )
    async def get_practice_history_sync_plan(
        page_limit: int = Query(default=50, ge=1, le=100),
        max_pages: int = Query(default=10, ge=1, le=50),
        instrument: str | None = Query(default=None, min_length=3, max_length=20),
        db: Session = Depends(get_db),
    ) -> Dict[str, object]:
        """Return a local incremental scan plan; does not call the broker."""
        from app.models import PracticeHistorySyncStateModel
        state = db.get(PracticeHistorySyncStateModel, f"PRACTICE::{instrument or '*'}")
        try:
            return build_incremental_sync_plan(
                state, page_limit=page_limit, instrument_filter=instrument, max_pages=max_pages
            )
        except ValueError as exc:
            raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail=str(exc)) from exc

    @application.post(
        "/api/v1/market/closed-position-history/sync-checkpoint",
        dependencies=[Depends(verify_bearer_token)],
        tags=["Market Data", "History Audit"],
    )
    async def checkpoint_practice_history_sync(
        payload: Dict[str, object],
        evidence_id: str = Query(..., min_length=8, max_length=64),
        db: Session = Depends(get_db),
    ) -> Dict[str, object]:
        """Advance the local sync checkpoint only after a complete, clean page audit."""
        capture_ids = payload.get("capture_ids")
        if not isinstance(capture_ids, list) or not capture_ids or len(capture_ids) > 200:
            raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail="capture_ids must contain 1 to 200 IDs.")
        if any(not isinstance(value, str) or not value.strip() for value in capture_ids) or len(set(capture_ids)) != len(capture_ids):
            raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail="Capture IDs must be unique non-empty strings.")
        from app.models import HistoryMappingEvidenceModel
        evidence_snapshot = db.get(HistoryMappingEvidenceModel, evidence_id)
        if evidence_snapshot is None:
            raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Mapping evidence snapshot not found.")
        try:
            evidence_profile = json.loads(evidence_snapshot.schema_profile_json)
            mapping_data = json.loads(evidence_snapshot.mapping_json)
            evidence_data = json.loads(evidence_snapshot.evidence_json)
            digest_input = json.dumps({
                "schema_profile": evidence_profile,
                "mapping": mapping_data,
                "evidence": evidence_data.get("items", []),
                "reviewer": evidence_data.get("reviewer", ""),
                "approved": bool(evidence_data.get("approved", False)),
                "source_version": evidence_data.get("source_version", ""),
            }, sort_keys=True, separators=(",", ":"), ensure_ascii=False)
            evidence_digest = __import__("hashlib").sha256(digest_input.encode("utf-8")).hexdigest()
            if not evidence_snapshot.approved or evidence_data.get("approved") is not True or evidence_digest != evidence_snapshot.evidence_sha256:
                raise ValueError("Evidence approval or digest verification failed.")
            from app.connectors.history_mapping import HistoryFieldMapping
            from app.connectors.history_mapping_review import FieldEvidence, review_history_mapping
            mapping = HistoryFieldMapping(**mapping_data)
            field_evidence = [FieldEvidence(**item) for item in evidence_data.get("items", [])]
            review = review_history_mapping(mapping, field_evidence, evidence_profile)
            if not review.accepted:
                raise ValueError("Mapping evidence review is not accepted.")
        except (TypeError, ValueError, KeyError, json.JSONDecodeError):
            raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail="Mapping evidence failed integrity checks.")
        captures = []
        for capture_id in capture_ids:
            capture = get_practice_history_capture(db, capture_id)
            if capture is None:
                raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail=f"History capture not found: {capture_id}")
            if json.loads(capture.schema_profile_json) != evidence_profile:
                raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail="Capture schema does not match mapping evidence.")
            captures.append(capture)
        report = audit_history_pages(captures, broker_order_id_path=mapping.order_id)
        if report["status"] != "PAGINATION_COMPLETE_READ_ONLY":
            raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail={"message": "Pagination audit is not complete; checkpoint was not advanced.", "report": report})
        ids = []
        for capture in captures:
            raw = json.loads(capture.raw_payload_json)
            records = raw if isinstance(raw, list) else [raw]
            for record in records:
                value = record
                for part in mapping.order_id.split("."):
                    value = value.get(part) if isinstance(value, dict) else None
                if value is not None:
                    ids.append(str(value).strip())
        terminal_capture = max(captures, key=lambda item: item.requested_offset)
        try:
            state = save_incremental_sync_checkpoint(
                db,
                instrument_filter=terminal_capture.instrument_filter,
                page_limit=terminal_capture.requested_limit,
                capture_id=terminal_capture.capture_id,
                payload_sha256=terminal_capture.payload_sha256,
                broker_order_ids=ids,
            )
        except ValueError as exc:
            raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail=str(exc)) from exc
        return {
            "status": "CHECKPOINT_ADVANCED",
            "sync_key": state.sync_key,
            "last_capture_id": state.last_capture_id,
            "last_payload_sha256": state.last_payload_sha256,
            "known_broker_order_ids": len(json.loads(state.recent_broker_ids_json)),
            "last_completed_at": state.last_completed_at.isoformat() if state.last_completed_at else None,
            "next_scan_starts_at_offset": 0,
            "strategy": "OVERLAPPING_HEAD_SCAN",
            "read_only": True,
            "learning_eligible": False,
        }

    @application.get(
        "/api/v1/market/closed-position-history/workflows/{batch_id}/audit",
        dependencies=[Depends(verify_bearer_token)],
        tags=["Market Data", "History Audit"],
    )
    async def get_practice_history_workflow_audit(
        batch_id: str,
        limit: int = Query(default=100, ge=1, le=500),
        db: Session = Depends(get_db),
    ) -> List[Dict[str, object]]:
        """Read persisted local reconciliation audit rows for a workflow batch."""
        rows = list_reconciliation_results(db, batch_id=batch_id, limit=limit)
        return [{
            "audit_id": row.audit_id,
            "batch_id": row.batch_id,
            "local_order_id": row.local_order_id,
            "broker_order_id": row.broker_order_id,
            "status": row.status,
            "identity_matched": row.identity_matched,
            "instrument_matched": row.instrument_matched,
            "expiry_matched": row.expiry_matched,
            "learning_eligible": False,
            "reason": row.reason,
            "evidence_id": row.evidence_id,
            "created_at": row.created_at.isoformat(),
        } for row in rows]

    @application.post(
        "/api/v1/market/closed-position-history/mapping-evidence",
        dependencies=[Depends(verify_bearer_token)],
        tags=["Market Data", "History Audit"],
    )
    async def create_history_mapping_evidence(
        payload: Dict[str, object],
        db: Session = Depends(get_db),
    ) -> Dict[str, object]:
        """Persist an explicitly reviewed mapping snapshot in the local database."""
        required = ("schema_profile", "mapping", "evidence", "reviewer", "approved", "source_version")
        if any(key not in payload for key in required):
            raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail="Required mapping evidence fields are missing.")
        if not isinstance(payload["schema_profile"], dict) or not isinstance(payload["mapping"], dict):
            raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail="Schema profile and mapping must be objects.")
        if not isinstance(payload["evidence"], list) or not isinstance(payload["approved"], bool):
            raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail="Evidence must be an array and approved must be boolean.")
        if not isinstance(payload["reviewer"], str) or not isinstance(payload["source_version"], str):
            raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail="Reviewer and source version must be strings.")
        try:
            row = save_mapping_evidence(
                db,
                schema_profile=payload["schema_profile"],
                mapping=payload["mapping"],
                evidence=payload["evidence"],
                reviewer=payload["reviewer"],
                approved=payload["approved"],
                source_version=payload["source_version"],
            )
        except (TypeError, ValueError) as exc:
            raise HTTPException(status_code=status.HTTP_422_UNPROCESSABLE_ENTITY, detail=str(exc)) from exc
        return {
            "evidence_id": row.evidence_id,
            "evidence_sha256": row.evidence_sha256,
            "approved": row.approved,
            "reviewer": row.reviewer,
            "source_version": row.source_version,
            "created_at": row.created_at.isoformat(),
            "read_only": True,
        }

    @application.post(
        "/api/v1/market/closed-position-history/captures/{capture_id}/reconcile",
        dependencies=[Depends(verify_bearer_token)],
        tags=["Market Data", "History Audit"],
    )
    async def reconcile_captured_practice_history(
        capture_id: str,
        evidence_id: str = Query(..., min_length=8, max_length=64),
        db: Session = Depends(get_db),
    ) -> Dict[str, object]:
        """Run a local-only, read-only reconciliation against Practice orders."""
        capture = get_practice_history_capture(db, capture_id)
        if capture is None:
            raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="History capture not found.")
        from app.models import HistoryMappingEvidenceModel
        snapshot = db.get(HistoryMappingEvidenceModel, evidence_id)
        if snapshot is None:
            raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Mapping evidence snapshot not found.")
        local_orders = db.query(OrderRecordModel).filter(OrderRecordModel.mode == "PRACTICE").all()
        report = build_capture_reconciliation(capture=capture, evidence_snapshot=snapshot, local_orders=local_orders)
        if report["status"] == "COMPLETED_READ_ONLY":
            from app.connectors.history_reconciliation import ReconciliationResult
            audit_results = [
                ReconciliationResult(
                    local_order_id=item["local_order_id"],
                    broker_order_id=item["broker_order_id"],
                    status=item["status"],
                    identity_matched=item["identity_matched"],
                    instrument_matched=item["instrument_matched"],
                    expiry_matched=item["expiry_matched"],
                    learning_eligible=False,
                    reason=item["reason"],
                )
                for item in report["results"]
            ]
            saved = save_reconciliation_results(
                db, batch_id=report["batch_id"], results=audit_results, evidence_id=evidence_id
            )
            report["audit_count"] = len(saved)
        else:
            report["audit_count"] = 0
        return report

    @application.get(
        "/api/v1/market/assets",
        response_model=List[BrokerAssetSchema],
        dependencies=[Depends(verify_bearer_token)],
        tags=["Market Data"],
    )
    async def get_broker_assets() -> List[BrokerAssetSchema]:
        active = require_cripsy_market_connector()
        try:
            return [BrokerAssetSchema(**item) for item in await active.get_assets()]
        except (ConnectionError, PermissionError) as exc:
            raise HTTPException(status_code=status.HTTP_503_SERVICE_UNAVAILABLE, detail=str(exc)) from exc
        except Exception as exc:
            raise HTTPException(status_code=status.HTTP_502_BAD_GATEWAY, detail="Cripsy asset catalog request failed or returned invalid data.") from exc

    @application.get(
        "/api/v1/market/assets/{instrument}/status",
        response_model=BrokerAssetStatusSchema,
        dependencies=[Depends(verify_bearer_token)],
        tags=["Market Data"],
    )
    async def get_broker_asset_status(instrument: str) -> BrokerAssetStatusSchema:
        if not INSTRUMENT_PATTERN.match(instrument):
            raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail="Invalid instrument format.")
        active = require_cripsy_market_connector()
        try:
            return BrokerAssetStatusSchema(symbol=instrument, status=await active.get_asset_status(instrument))
        except (ConnectionError, PermissionError) as exc:
            raise HTTPException(status_code=status.HTTP_503_SERVICE_UNAVAILABLE, detail=str(exc)) from exc
        except Exception as exc:
            raise HTTPException(status_code=status.HTTP_502_BAD_GATEWAY, detail="Cripsy asset status request failed.") from exc

    @application.get(
        "/api/v1/market/payout",
        response_model=BrokerPayoutSchema,
        dependencies=[Depends(verify_bearer_token)],
        tags=["Market Data"],
    )
    async def get_broker_payout(
        instrument: str = Query(..., min_length=3, max_length=20),
        expiration_seconds: int = Query(default=60, ge=1, le=86400),
    ) -> BrokerPayoutSchema:
        if not INSTRUMENT_PATTERN.match(instrument):
            raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail="Invalid instrument format.")
        active = require_cripsy_market_connector()
        try:
            return BrokerPayoutSchema(**await active.get_payout(instrument, expiration_seconds))
        except (ConnectionError, PermissionError) as exc:
            raise HTTPException(status_code=status.HTTP_503_SERVICE_UNAVAILABLE, detail=str(exc)) from exc
        except Exception as exc:
            raise HTTPException(status_code=status.HTTP_502_BAD_GATEWAY, detail="Cripsy payout is unavailable for this asset/expiry.") from exc

    @application.get(
        "/api/v1/market/ticks",
        response_model=List[BrokerTickSchema],
        dependencies=[Depends(verify_bearer_token)],
        tags=["Market Data"],
    )
    async def get_broker_ticks(
        instrument: str = Query(..., min_length=3, max_length=20),
        seconds: float = Query(default=2.0, ge=0.1, le=5.0),
    ) -> List[BrokerTickSchema]:
        if not INSTRUMENT_PATTERN.match(instrument):
            raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail="Invalid instrument format.")
        active = require_cripsy_market_connector()
        try:
            return [BrokerTickSchema(**item) for item in await active.get_ticks(instrument, seconds)]
        except (ConnectionError, PermissionError) as exc:
            raise HTTPException(status_code=status.HTTP_503_SERVICE_UNAVAILABLE, detail=str(exc)) from exc
        except Exception as exc:
            raise HTTPException(status_code=status.HTTP_502_BAD_GATEWAY, detail="Cripsy tick stream request failed.") from exc

    @application.get(
        "/api/v1/candles",
        response_model=List[CandleSchema],
        dependencies=[Depends(verify_bearer_token)],
        tags=["Market Data"],
    )
    async def get_candles(
        instrument: str = Query(default="EUR/USD", min_length=3, max_length=20),
        timeframe: str = Query(default="1m", pattern=r"^(1m|5m|15m)$"),
        limit: int = Query(default=80, ge=25, le=500),
        db: Session = Depends(get_db),
    ) -> List[CandleSchema]:
        if not INSTRUMENT_PATTERN.match(instrument):
            raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail="Invalid instrument format.")
        candles = await connector.get_candles(instrument=instrument, timeframe=timeframe, limit=limit)
        valid, reason = MarketIntelligenceEngine.validate_candles(candles)
        if not valid:
            raise HTTPException(status_code=status.HTTP_422_UNPROCESSABLE_ENTITY, detail=reason)
        HistoricalCandleRepository.upsert_candles(db, instrument, timeframe, candles, source=connector.name)
        return [CandleSchema(**c) for c in candles]

    @application.get(
        "/api/v1/market/iqair",
        response_model=IQAirResponse,
        dependencies=[Depends(verify_bearer_token)],
        tags=["Market Data"],
    )
    async def get_iqair_data(
        city: str = Query(default="London", min_length=2, max_length=50),
        state: str = Query(default="London", min_length=2, max_length=50),
        country: str = Query(default="United Kingdom", min_length=2, max_length=50),
    ) -> IQAirResponse:
        client = IQAirClient(api_key=settings.iqair_api_key if hasattr(settings, "iqair_api_key") else None)
        data = await client.get_city_air_quality(city=city, state=state, country=country)
        return IQAirResponse(**data)

    @application.get(
        "/api/v1/candles/history",
        response_model=List[CandleSchema],
        dependencies=[Depends(verify_bearer_token)],
        tags=["Market Data"],
    )
    async def get_candle_history(
        instrument: str = Query(default="EUR/USD", min_length=3, max_length=20),
        timeframe: str = Query(default="1m", pattern=r"^(1m|5m|15m)$"),
        limit: int = Query(default=120, ge=25, le=600),
        db: Session = Depends(get_db),
    ) -> List[CandleSchema]:
        if not INSTRUMENT_PATTERN.match(instrument):
            raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail="Invalid instrument format.")
        stored = HistoricalCandleRepository.get_candles(db, instrument, timeframe, limit=limit)
        if len(stored) < limit:
            seeded = await connector.get_candles(instrument=instrument, timeframe=timeframe, limit=limit)
            valid, reason = MarketIntelligenceEngine.validate_candles(seeded)
            if not valid:
                raise HTTPException(status_code=status.HTTP_422_UNPROCESSABLE_ENTITY, detail=reason)
            HistoricalCandleRepository.upsert_candles(db, instrument, timeframe, seeded, source=connector.name)
            stored = HistoricalCandleRepository.get_candles(db, instrument, timeframe, limit=limit)
        return [CandleSchema(**c) for c in stored]

    @application.post(
        "/api/v1/candles/history/ingest",
        response_model=CandleHistoryIngestResponse,
        dependencies=[Depends(verify_bearer_token)],
        tags=["Market Data"],
    )
    async def ingest_candle_history(
        payload: CandleHistoryIngestRequest,
        db: Session = Depends(get_db),
    ) -> CandleHistoryIngestResponse:
        if not INSTRUMENT_PATTERN.match(payload.instrument):
            raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail="Invalid instrument format.")
        raw = [c.model_dump() for c in payload.candles]
        tf_sec = {"1m": 60, "5m": 300, "15m": 900}[payload.timeframe]
        quality = MarketIntelligenceEngine.inspect_candles(raw, expected_timeframe_sec=tf_sec)
        if not quality.valid:
            raise HTTPException(status_code=status.HTTP_422_UNPROCESSABLE_ENTITY, detail=quality.reason)
        inserted = HistoricalCandleRepository.upsert_candles(
            db=db,
            instrument=payload.instrument,
            timeframe=payload.timeframe,
            candles=raw,
            source=payload.source,
        )
        total = HistoricalCandleRepository.count_candles(db, payload.instrument, payload.timeframe)
        return CandleHistoryIngestResponse(
            instrument=payload.instrument,
            timeframe=payload.timeframe,
            received_count=len(raw),
            inserted_count=inserted,
            total_stored=total,
        )

    @application.get(
        "/api/v1/signals/latest",
        response_model=SignalResponse,
        dependencies=[Depends(verify_bearer_token)],
        tags=["Intelligence"],
    )
    async def get_latest_signal(
        instrument: str = Query(default="EUR/USD", min_length=3, max_length=20),
        timeframe: str = Query(default="1m", pattern=r"^(1m|5m|15m)$"),
        db: Session = Depends(get_db),
    ) -> SignalResponse:
        if not INSTRUMENT_PATTERN.match(instrument):
            raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail="Invalid instrument format.")
        candles = await connector.get_candles(instrument=instrument, timeframe=timeframe, limit=80)
        valid, reason = MarketIntelligenceEngine.validate_candles(candles)
        if not valid:
            raise HTTPException(status_code=status.HTTP_422_UNPROCESSABLE_ENTITY, detail=reason)
        active = replace(
            strategy_engine.get_active_strategy(),
            instrument=instrument,
            timeframe=timeframe,
        )
        snapshot = TechnicalAnalysisEngine.analyze(candles, active)
        result = ml_inference.infer_signal(
            db=db,
            instrument=instrument,
            timeframe=timeframe,
            candles_1m=candles,
            snapshot_1m=snapshot,
            mtf_report=None,
            strategy=active,
        )
        return SignalResponse.from_domain(result)

    @application.get(
        "/api/v1/market/intelligence",
        response_model=MarketIntelligenceResponse,
        dependencies=[Depends(verify_bearer_token)],
        tags=["Intelligence"],
    )
    async def get_market_intelligence(
        instrument: str = Query(default="EUR/USD", min_length=3, max_length=20),
        db: Session = Depends(get_db),
    ) -> MarketIntelligenceResponse:
        if not INSTRUMENT_PATTERN.match(instrument):
            raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail="Invalid instrument format.")

        candles_1m = await connector.get_candles(instrument=instrument, timeframe="1m", limit=120)
        candles_5m = await connector.get_candles(instrument=instrument, timeframe="5m", limit=80)
        candles_15m = await connector.get_candles(instrument=instrument, timeframe="15m", limit=80)

        quality = MarketIntelligenceEngine.inspect_candles(candles_1m, expected_timeframe_sec=60)
        if not quality.valid:
            raise HTTPException(status_code=status.HTTP_422_UNPROCESSABLE_ENTITY, detail=quality.reason)

        HistoricalCandleRepository.upsert_candles(db, instrument, "1m", candles_1m, source=connector.name)
        HistoricalCandleRepository.upsert_candles(db, instrument, "5m", candles_5m, source=connector.name)
        HistoricalCandleRepository.upsert_candles(db, instrument, "15m", candles_15m, source=connector.name)

        active = replace(strategy_engine.get_active_strategy(), instrument=instrument, timeframe="1m")
        snap_1m = TechnicalAnalysisEngine.analyze(candles_1m, active)
        mtf = MultiTimeframeEngine.evaluate(
            instrument=instrument,
            candles_by_tf={"1m": candles_1m, "5m": candles_5m, "15m": candles_15m},
            strategy=active,
        )
        signal = ml_inference.infer_signal(
            db=db,
            instrument=instrument,
            timeframe="1m",
            candles_1m=candles_1m,
            snapshot_1m=snap_1m,
            mtf_report=mtf,
            strategy=active,
        )

        return MarketIntelligenceResponse(
            instrument=instrument,
            data_quality=DataQualityReportSchema.from_domain(quality),
            mtf_report=MultiTimeframeReportSchema.from_domain(mtf),
            signal=SignalResponse.from_domain(signal),
        )

    @application.post(
        "/api/v1/ml/train",
        response_model=ModelRegistryItemResponse,
        dependencies=[Depends(verify_bearer_token)],
        tags=["Machine Learning"],
    )
    async def train_ml_model(
        payload: TrainModelRequest,
        db: Session = Depends(get_db),
    ) -> ModelRegistryItemResponse:
        if not INSTRUMENT_PATTERN.match(payload.instrument):
            raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail="Invalid instrument format.")

        candles_1m = HistoricalCandleRepository.get_candles(
            db, payload.instrument, payload.timeframe, limit=payload.total_bars
        )
        if len(candles_1m) < payload.total_bars:
            seeded = await connector.get_candles(
                instrument=payload.instrument, timeframe=payload.timeframe, limit=payload.total_bars
            )
            HistoricalCandleRepository.upsert_candles(db, payload.instrument, payload.timeframe, seeded, source=connector.name)
            candles_1m = HistoricalCandleRepository.get_candles(
                db, payload.instrument, payload.timeframe, limit=payload.total_bars
            )

        active = replace(strategy_engine.get_active_strategy(), instrument=payload.instrument, timeframe=payload.timeframe)
        gate_policy = ValidationGatePolicy(
            max_brier_score=payload.max_brier_score,
            max_ece=payload.max_ece,
            min_accuracy=payload.min_accuracy,
        )
        try:
            outcome = ModelTrainer.train_and_validate(
                instrument=payload.instrument,
                timeframe=payload.timeframe,
                candles_1m=candles_1m,
                strategy=active,
                artifacts_dir=artifacts_dir,
                algorithm=payload.algorithm,
                payout_rate=payload.payout_rate,
                execution_delay_bars=payload.execution_delay_bars,
                gate_policy=gate_policy,
            )
        except ValueError as exc:
            raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail=str(exc)) from exc

        row = ModelRegistryService.record_training_outcome(db, outcome)
        return ModelRegistryItemResponse.from_orm_model(row)

    @application.get(
        "/api/v1/ml/models",
        response_model=List[ModelRegistryItemResponse],
        dependencies=[Depends(verify_bearer_token)],
        tags=["Machine Learning"],
    )
    async def list_ml_models(
        instrument: str | None = Query(default=None, min_length=3, max_length=20),
        limit: int = Query(default=50, ge=1, le=200),
        db: Session = Depends(get_db),
    ) -> List[ModelRegistryItemResponse]:
        if instrument is not None and not INSTRUMENT_PATTERN.match(instrument):
            raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail="Invalid instrument format.")
        rows = ModelRegistryService.list_models(db, instrument=instrument, limit=limit)
        return [ModelRegistryItemResponse.from_orm_model(r) for r in rows]

    @application.get(
        "/api/v1/ml/active",
        response_model=ModelRegistryItemResponse | None,
        dependencies=[Depends(verify_bearer_token)],
        tags=["Machine Learning"],
    )
    async def get_active_ml_model(
        instrument: str = Query(default="EUR/USD", min_length=3, max_length=20),
        timeframe: str = Query(default="1m", pattern=r"^(1m|5m|15m)$"),
        db: Session = Depends(get_db),
    ) -> ModelRegistryItemResponse | None:
        if not INSTRUMENT_PATTERN.match(instrument):
            raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail="Invalid instrument format.")
        row = ModelRegistryService.get_active_model(db, instrument=instrument, timeframe=timeframe)
        return ModelRegistryItemResponse.from_orm_model(row) if row is not None else None

    @application.post(
        "/api/v1/ml/models/{model_id}/promote",
        response_model=ModelRegistryItemResponse,
        dependencies=[Depends(verify_bearer_token)],
        tags=["Machine Learning"],
    )
    async def promote_ml_model(
        model_id: str,
        payload: PromoteModelRequest,
        db: Session = Depends(get_db),
    ) -> ModelRegistryItemResponse:
        try:
            row = ModelRegistryService.promote_model(
                db=db,
                model_id=model_id,
                artifacts_dir=artifacts_dir,
                owner_confirmed=payload.owner_confirmed,
            )
            ml_inference.clear_cache()
            return ModelRegistryItemResponse.from_orm_model(row)
        except PermissionError as exc:
            raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail=str(exc)) from exc
        except (KeyError, FileNotFoundError) as exc:
            raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail=str(exc)) from exc
        except ValueError as exc:
            raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail=str(exc)) from exc

    @application.post(
        "/api/v1/ml/models/{model_id}/drift-check",
        response_model=ModelDriftCheckResponse,
        dependencies=[Depends(verify_bearer_token)],
        tags=["Machine Learning"],
    )
    async def check_ml_model_drift(
        model_id: str,
        db: Session = Depends(get_db),
    ) -> ModelDriftCheckResponse:
        target = db.get(ModelRegistryModel, model_id)
        if target is None:
            raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail=f"Model '{model_id}' not found.")

        recent_candles = await connector.get_candles(
            instrument=target.instrument,
            timeframe=target.timeframe,
            limit=120,
        )
        orders = (
            db.query(OrderRecordModel)
            .filter(OrderRecordModel.instrument == target.instrument)
            .all()
        )
        active = replace(
            strategy_engine.get_active_strategy(),
            instrument=target.instrument,
            timeframe=target.timeframe,
        )
        try:
            updated_row, report = ModelRegistryService.evaluate_model_drift(
                db=db,
                model_id=model_id,
                recent_candles=recent_candles,
                orders=orders,
                strategy=active,
            )
        except KeyError as exc:
            raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail=str(exc)) from exc
        except ValueError as exc:
            raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail=str(exc)) from exc

        return ModelDriftCheckResponse(
            model_id=report.model_id,
            drift_status=report.drift_status,
            drift_score=report.drift_score,
            feature_drift_score=report.feature_drift_score,
            drifted_features=report.drifted_features,
            live_settled_trades=report.live_settled_trades,
            live_win_rate=report.live_win_rate,
            baseline_win_rate=report.baseline_win_rate,
            win_rate_drop=report.win_rate_drop,
            drift_notes=report.drift_notes,
            recommend_rollback=report.recommend_rollback,
            checked_at=updated_row.last_drift_checked_at or updated_row.created_at,
        )

    @application.post(
        "/api/v1/ml/models/{model_id}/rollback",
        response_model=ModelRegistryItemResponse,
        dependencies=[Depends(verify_bearer_token)],
        tags=["Machine Learning"],
    )
    async def rollback_ml_model(
        model_id: str,
        payload: RollbackModelRequest,
        db: Session = Depends(get_db),
    ) -> ModelRegistryItemResponse:
        try:
            row = ModelRegistryService.rollback_model(
                db=db,
                target_model_id=model_id,
                artifacts_dir=artifacts_dir,
                owner_confirmed=payload.owner_confirmed,
                reason=payload.reason,
            )
            ml_inference.clear_cache()
            return ModelRegistryItemResponse.from_orm_model(row)
        except PermissionError as exc:
            raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail=str(exc)) from exc
        except (KeyError, FileNotFoundError) as exc:
            raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail=str(exc)) from exc
        except ValueError as exc:
            raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail=str(exc)) from exc

    @application.post(
        "/api/v1/replay/start",
        response_model=ReplayEvaluationResponse,
        dependencies=[Depends(verify_bearer_token)],
        tags=["Replay"],
    )
    async def start_replay(
        payload: ReplayStartRequest,
        db: Session = Depends(get_db),
    ) -> ReplayEvaluationResponse:
        if not INSTRUMENT_PATTERN.match(payload.instrument):
            raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail="Invalid instrument format.")
        if payload.initial_window > payload.total_bars:
            raise HTTPException(
                status_code=status.HTTP_400_BAD_REQUEST,
                detail="initial_window cannot exceed total_bars.",
            )

        stored_1m = HistoricalCandleRepository.get_candles(db, payload.instrument, "1m", limit=payload.total_bars)
        if len(stored_1m) < payload.total_bars:
            seeded = await connector.get_candles(instrument=payload.instrument, timeframe="1m", limit=payload.total_bars)
            HistoricalCandleRepository.upsert_candles(db, payload.instrument, "1m", seeded, source=connector.name)
            stored_1m = HistoricalCandleRepository.get_candles(db, payload.instrument, "1m", limit=payload.total_bars)

        try:
            replay_engine.start(
                instrument=payload.instrument,
                candles_1m=stored_1m,
                initial_window=payload.initial_window,
            )
            active = replace(strategy_engine.get_active_strategy(), instrument=payload.instrument, timeframe="1m")
            eval_res = replay_engine.evaluate_current(active)
        except ValueError as exc:
            raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail=str(exc)) from exc

        return ReplayEvaluationResponse(
            replay_state=ReplayStateResponse.from_domain(eval_res.state),
            data_quality=DataQualityReportSchema.from_domain(eval_res.data_quality),
            mtf_report=MultiTimeframeReportSchema.from_domain(eval_res.mtf_report),
            signal=SignalResponse.from_domain(eval_res.signal),
        )

    @application.post(
        "/api/v1/replay/step",
        response_model=ReplayEvaluationResponse,
        dependencies=[Depends(verify_bearer_token)],
        tags=["Replay"],
    )
    async def step_replay(payload: ReplayStepRequest) -> ReplayEvaluationResponse:
        try:
            replay_engine.step(payload.steps)
            state = replay_engine.get_state()
            active = replace(strategy_engine.get_active_strategy(), instrument=state.instrument, timeframe="1m")
            eval_res = replay_engine.evaluate_current(active)
        except (RuntimeError, ValueError) as exc:
            raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail=str(exc)) from exc

        return ReplayEvaluationResponse(
            replay_state=ReplayStateResponse.from_domain(eval_res.state),
            data_quality=DataQualityReportSchema.from_domain(eval_res.data_quality),
            mtf_report=MultiTimeframeReportSchema.from_domain(eval_res.mtf_report),
            signal=SignalResponse.from_domain(eval_res.signal),
        )

    @application.post(
        "/api/v1/replay/reset",
        response_model=ReplayEvaluationResponse,
        dependencies=[Depends(verify_bearer_token)],
        tags=["Replay"],
    )
    async def reset_replay() -> ReplayEvaluationResponse:
        try:
            replay_engine.reset()
            state = replay_engine.get_state()
            active = replace(strategy_engine.get_active_strategy(), instrument=state.instrument, timeframe="1m")
            eval_res = replay_engine.evaluate_current(active)
        except RuntimeError as exc:
            raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail=str(exc)) from exc

        return ReplayEvaluationResponse(
            replay_state=ReplayStateResponse.from_domain(eval_res.state),
            data_quality=DataQualityReportSchema.from_domain(eval_res.data_quality),
            mtf_report=MultiTimeframeReportSchema.from_domain(eval_res.mtf_report),
            signal=SignalResponse.from_domain(eval_res.signal),
        )

    @application.get(
        "/api/v1/replay/state",
        response_model=ReplayStateResponse,
        dependencies=[Depends(verify_bearer_token)],
        tags=["Replay"],
    )
    async def get_replay_state() -> ReplayStateResponse:
        return ReplayStateResponse.from_domain(replay_engine.get_state())

    @application.get(
        "/api/v1/strategy",
        response_model=StrategyParameters,
        dependencies=[Depends(verify_bearer_token)],
        tags=["Strategy"],
    )
    async def get_strategy() -> StrategyParameters:
        return StrategyParameters(**asdict(strategy_engine.get_active_strategy()))

    @application.put(
        "/api/v1/strategy",
        response_model=StrategyParameters,
        dependencies=[Depends(verify_bearer_token)],
        tags=["Strategy"],
    )
    async def update_strategy(params: StrategyParameters) -> StrategyParameters:
        updated = strategy_engine.update_strategy(params.to_domain())
        return StrategyParameters(**asdict(updated))

    @application.get(
        "/api/v1/strategies",
        response_model=StrategySelectionReportSchema,
        dependencies=[Depends(verify_bearer_token)],
        tags=["Strategy"],
    )
    async def list_strategy_modules(
        instrument: str = Query(default="EUR/USD", min_length=3, max_length=20),
        timeframe: str = Query(default="1m", pattern=r"^(1m|5m|15m)$"),
        db: Session = Depends(get_db),
    ) -> StrategySelectionReportSchema:
        if not INSTRUMENT_PATTERN.match(instrument):
            raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail="Invalid instrument format.")
        candles = HistoricalCandleRepository.get_candles(db, instrument, timeframe, limit=120)
        if len(candles) < 60:
            candles = await connector.get_candles(instrument=instrument, timeframe=timeframe, limit=120)
        active = replace(strategy_engine.get_active_strategy(), instrument=instrument, timeframe=timeframe)
        snap = TechnicalAnalysisEngine.analyze(candles, active)
        orders = db.query(OrderRecordModel).order_by(OrderRecordModel.created_at.desc()).limit(100).all()
        report = strategy_engine.build_report(candles=candles, current_regime=snap.regime, orders=orders)
        return StrategySelectionReportSchema.from_domain(report)

    @application.post(
        "/api/v1/strategies/select",
        response_model=StrategySelectionReportSchema,
        dependencies=[Depends(verify_bearer_token)],
        tags=["Strategy"],
    )
    async def select_strategy_module(
        payload: SelectStrategyRequest,
        db: Session = Depends(get_db),
    ) -> StrategySelectionReportSchema:
        if not INSTRUMENT_PATTERN.match(payload.instrument):
            raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail="Invalid instrument format.")
        candles = HistoricalCandleRepository.get_candles(db, payload.instrument, payload.timeframe, limit=120)
        if len(candles) < 60:
            candles = await connector.get_candles(instrument=payload.instrument, timeframe=payload.timeframe, limit=120)
        active = replace(strategy_engine.get_active_strategy(), instrument=payload.instrument, timeframe=payload.timeframe)
        snap = TechnicalAnalysisEngine.analyze(candles, active)
        orders = db.query(OrderRecordModel).order_by(OrderRecordModel.created_at.desc()).limit(100).all()
        try:
            report = strategy_engine.select_strategy(
                candles=candles,
                current_regime=snap.regime,
                strategy_id=payload.strategy_id,
                auto_select=payload.auto_select,
                orders=orders,
            )
        except KeyError as exc:
            raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail=str(exc)) from exc
        except ValueError as exc:
            raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail=str(exc)) from exc
        return StrategySelectionReportSchema.from_domain(report)

    @application.get(
        "/api/v1/state",
        response_model=TradingStateResponse,
        dependencies=[Depends(verify_bearer_token)],
        tags=["System"],
    )
    async def get_trading_state(db: Session = Depends(get_db)) -> TradingStateResponse:
        state = TradeExecutionEngine.get_or_create_state(db)
        policy = TradeExecutionEngine.get_or_create_policy(db)
        summary = TradeExecutionEngine.get_or_create_daily_summary(db)
        balance = await connector.get_balance()
        win_rate = round((summary.wins / summary.total_trades) * 100.0, 2) if summary.total_trades > 0 else 0.0
        return TradingStateResponse(
            execution_mode=ExecutionMode(state.execution_mode),
            connector_name=connector.name,
            connector_connected=connector.connected,
            live_authorized=bool(connector.live_authorized and settings.allow_live_trading),
            balance=balance,
            total_trades_today=summary.total_trades,
            wins_today=summary.wins,
            losses_today=summary.losses,
            net_pnl_today=summary.net_pnl,
            consecutive_losses=summary.consecutive_losses,
            emergency_stopped=policy.emergency_stopped,
            win_rate_pct=win_rate,
            unresolved_orders_count=TradeExecutionEngine.count_unresolved_orders(db),
        )

    @application.post(
        "/api/v1/orders",
        response_model=OrderSubmitResponse,
        dependencies=[Depends(verify_bearer_token)],
        tags=["Execution"],
    )
    async def submit_order(
        request: OrderSubmitRequest,
        db: Session = Depends(get_db),
    ) -> OrderSubmitResponse:
        if isinstance(connector, CripsyPracticeConnector):
            # Cripsy order submission is explicitly DEMO-only. Recheck both
            # session and active balance immediately before entering the engine.
            try:
                snapshot = await connector.get_balance_snapshot()
            except (ConnectionError, PermissionError) as exc:
                raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail=str(exc)) from exc
            if snapshot.get("account_type") != "PRACTICE":
                raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail="Cripsy Practice account verification failed.")
            if request.mode != ExecutionMode.DEMO:
                raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail="Cripsy broker orders require explicit DEMO execution mode.")
            if request.direction.value not in ("CALL", "PUT"):
                raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail="Cripsy classic orders support CALL or PUT only.")
            if request.expiry_seconds % 60:
                raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail="Cripsy classic expiry must be a whole number of minutes.")
        elif "CRIPSY_NATIVE" in connector.get_capabilities():
            raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail="Cripsy Practice connector is not authorized for this operation.")
        if not INSTRUMENT_PATTERN.match(request.instrument):
            raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail="Invalid instrument format.")
        try:
            return await execution_engine.execute_order(
                db=db,
                request=request,
                strategy=strategy_engine.get_active_strategy(),
            )
        except ExecutionAuthorizationError as exc:
            raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail=str(exc)) from exc
        except ExecutionValidationError as exc:
            raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail=str(exc)) from exc
        except ExecutionConnectorError as exc:
            raise HTTPException(status_code=status.HTTP_503_SERVICE_UNAVAILABLE, detail=str(exc)) from exc

    @application.get(
        "/api/v1/orders",
        response_model=List[OrderSubmitResponse],
        dependencies=[Depends(verify_bearer_token)],
        tags=["Execution"],
    )
    async def list_orders(
        limit: int = Query(default=50, ge=1, le=200),
        db: Session = Depends(get_db),
    ) -> List[OrderSubmitResponse]:
        rows = (
            db.query(OrderRecordModel)
            .order_by(OrderRecordModel.created_at.desc())
            .limit(limit)
            .all()
        )
        return [TradeExecutionEngine.to_order_response(r) for r in rows]

    @application.get(
        "/api/v1/orders/{order_id}",
        response_model=OrderSubmitResponse,
        dependencies=[Depends(verify_bearer_token)],
        tags=["Execution"],
    )
    async def get_order(order_id: str, db: Session = Depends(get_db)) -> OrderSubmitResponse:
        row = db.get(OrderRecordModel, order_id)
        if row is None:
            raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail=f"Order {order_id} not found.")
        return TradeExecutionEngine.to_order_response(row)

    @application.get(
        "/api/v1/orders/{order_id}/events",
        response_model=List[OrderLifecycleEventResponse],
        dependencies=[Depends(verify_bearer_token)],
        tags=["Execution"],
    )
    async def get_order_lifecycle_events(
        order_id: str,
        db: Session = Depends(get_db),
    ) -> List[OrderLifecycleEventResponse]:
        row = db.get(OrderRecordModel, order_id)
        if row is None:
            raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail=f"Order {order_id} not found.")
        return TradeExecutionEngine.list_order_events(db, order_id)

    @application.post(
        "/api/v1/trading/reconcile",
        response_model=ReconcileSummaryResponse,
        dependencies=[Depends(verify_bearer_token)],
        tags=["Execution"],
    )
    async def reconcile_all_unresolved_orders(
        db: Session = Depends(get_db),
    ) -> ReconcileSummaryResponse:
        return await execution_engine.reconcile_unresolved_orders(db)

    @application.post(
        "/api/v1/orders/{order_id}/reconcile",
        response_model=ReconcileSummaryResponse,
        dependencies=[Depends(verify_bearer_token)],
        tags=["Execution"],
    )
    async def reconcile_single_order(
        order_id: str,
        db: Session = Depends(get_db),
    ) -> ReconcileSummaryResponse:
        row = db.get(OrderRecordModel, order_id)
        if row is None:
            raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail=f"Order {order_id} not found.")
        return await execution_engine.reconcile_unresolved_orders(db, target_order_id=order_id)

    @application.get(
        "/api/v1/risk/policy",
        response_model=RiskPolicySchema,
        dependencies=[Depends(verify_bearer_token)],
        tags=["Risk"],
    )
    async def get_risk_policy(db: Session = Depends(get_db)) -> RiskPolicySchema:
        policy = TradeExecutionEngine.get_or_create_policy(db)
        return TradeExecutionEngine.policy_to_schema(policy)

    @application.put(
        "/api/v1/risk/policy",
        response_model=RiskPolicySchema,
        dependencies=[Depends(verify_bearer_token)],
        tags=["Risk"],
    )
    async def update_risk_policy(payload: RiskPolicySchema, db: Session = Depends(get_db)) -> RiskPolicySchema:
        policy = TradeExecutionEngine.get_or_create_policy(db)
        policy.max_trade_amount = payload.max_trade_amount
        policy.max_daily_loss = payload.max_daily_loss
        policy.max_consecutive_losses = payload.max_consecutive_losses
        policy.max_daily_trades = payload.max_daily_trades
        policy.max_portfolio_exposure = payload.max_portfolio_exposure
        policy.cooldown_minutes = payload.cooldown_minutes
        policy.emergency_stopped = payload.emergency_stopped
        policy.auto_trade_enabled = payload.auto_trade_enabled
        db.commit()
        db.refresh(policy)
        return TradeExecutionEngine.policy_to_schema(policy)

    @application.post(
        "/api/v1/risk/emergency-stop",
        response_model=RiskPolicySchema,
        dependencies=[Depends(verify_bearer_token)],
        tags=["Risk"],
    )
    async def trigger_emergency_stop(db: Session = Depends(get_db)) -> RiskPolicySchema:
        policy = TradeExecutionEngine.get_or_create_policy(db)
        policy.emergency_stopped = True
        policy.auto_trade_enabled = False
        db.commit()
        db.refresh(policy)
        return TradeExecutionEngine.policy_to_schema(policy)

    @application.post(
        "/api/v1/risk/reset-emergency-stop",
        response_model=RiskPolicySchema,
        dependencies=[Depends(verify_bearer_token)],
        tags=["Risk"],
    )
    async def reset_emergency_stop(db: Session = Depends(get_db)) -> RiskPolicySchema:
        policy = TradeExecutionEngine.get_or_create_policy(db)
        policy.emergency_stopped = False
        db.commit()
        db.refresh(policy)
        return TradeExecutionEngine.policy_to_schema(policy)

    @application.post(
        "/api/v1/mode",
        response_model=HealthResponse,
        dependencies=[Depends(verify_bearer_token)],
        tags=["Execution"],
    )
    async def switch_execution_mode(
        payload: ModeSwitchRequest,
        db: Session = Depends(get_db),
    ) -> HealthResponse:
        if payload.mode == ExecutionMode.LIVE:
            readiness = LiveReadinessEvaluator.evaluate(
                db=db,
                connector=connector,
                settings=settings,
                data_quality_ok=True,
                owner_confirmed=payload.explicit_live_confirmation,
            )
            if not readiness["overall_ready"]:
                raise HTTPException(
                    status_code=status.HTTP_403_FORBIDDEN,
                    detail="LIVE Gate blocked: " + "; ".join(readiness["blocking_reasons"]),
                )

        authorized, reason = ExecutionModeController.authorize_mode(
            requested_mode=payload.mode,
            connector=connector,
            allow_live_trading=settings.allow_live_trading,
            explicit_live_confirmation=payload.explicit_live_confirmation,
        )
        if not authorized:
            raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail=reason)

        state = TradeExecutionEngine.get_or_create_state(db)
        state.execution_mode = payload.mode.value
        db.commit()
        return HealthResponse(
            status="ok",
            connector=connector.name,
            capabilities=connector.get_capabilities(),
            live_authorized=bool(connector.live_authorized and settings.allow_live_trading),
            execution_mode=payload.mode,
        )

    @application.get(
        "/api/v1/evaluation/summary",
        dependencies=[Depends(verify_bearer_token)],
        tags=["Evaluation"],
    )
    async def get_evaluation_summary(db: Session = Depends(get_db)) -> Dict[str, object]:
        orders = db.query(OrderRecordModel).all()
        return LearningEvaluationEngine.summarize_orders(orders)

    @application.get(
        "/api/v1/trading/performance",
        response_model=TradingPerformanceResponse,
        dependencies=[Depends(verify_bearer_token)],
        tags=["Analytics"],
    )
    async def get_trading_performance(
        mode: str = Query(default="SIMULATION", pattern="^(SIMULATION|LIVE|DEMO|ALL)$"),
        db: Session = Depends(get_db),
    ) -> TradingPerformanceResponse:
        orders = db.query(OrderRecordModel).order_by(OrderRecordModel.created_at.asc()).all()
        report = LearningEvaluationEngine.build_performance_report(orders, mode_filter=mode)
        return TradingPerformanceResponse(**report)

    @application.post(
        "/api/v1/backtest/run",
        response_model=BacktestRunResponse,
        dependencies=[Depends(verify_bearer_token)],
        tags=["Analytics"],
    )
    async def run_walk_forward_backtest(
        payload: BacktestRunRequest,
        db: Session = Depends(get_db),
    ) -> BacktestRunResponse:
        if not INSTRUMENT_PATTERN.match(payload.instrument):
            raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail="Invalid instrument format.")
        candles = HistoricalCandleRepository.get_candles(
            db, payload.instrument, payload.timeframe, limit=payload.lookback_bars
        )
        if len(candles) < payload.lookback_bars:
            candles = await connector.get_candles(
                instrument=payload.instrument,
                timeframe=payload.timeframe,
                limit=payload.lookback_bars,
            )
            HistoricalCandleRepository.upsert_candles(
                db, payload.instrument, payload.timeframe, candles, source=connector.name
            )
        payout = INSTRUMENT_SPECS.get(payload.instrument, INSTRUMENT_SPECS["EUR/USD"])["payout"]
        try:
            res = WalkForwardBacktestEngine.run_backtest(
                candles=candles,
                instrument=payload.instrument,
                timeframe=payload.timeframe,
                strategy_id=payload.strategy_id,
                stake_amount=payload.stake_amount,
                payout_rate=payout,
                expiry_bars=payload.expiry_bars,
            )
        except KeyError as exc:
            raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail=str(exc)) from exc
        except ValueError as exc:
            raise HTTPException(status_code=status.HTTP_422_UNPROCESSABLE_ENTITY, detail=str(exc)) from exc
        return BacktestRunResponse(**res)

    @application.get(
        "/api/v1/trading/live-readiness",
        response_model=LiveReadinessResponse,
        dependencies=[Depends(verify_bearer_token)],
        tags=["Safety"],
    )
    async def get_live_readiness(db: Session = Depends(get_db)) -> LiveReadinessResponse:
        data_ok = True
        try:
            candles = await connector.get_candles(instrument="EUR/USD", timeframe="1m", limit=40)
            valid, _ = MarketIntelligenceEngine.validate_candles(candles)
            data_ok = valid
        except Exception:
            data_ok = False
        report = LiveReadinessEvaluator.evaluate(
            db=db,
            connector=connector,
            settings=settings,
            data_quality_ok=data_ok,
            owner_confirmed=False,
        )
        state = TradeExecutionEngine.get_or_create_state(db)
        report["current_mode"] = state.execution_mode
        return LiveReadinessResponse(**report)

    @application.get(
        "/api/v1/system/diagnostics",
        response_model=SystemDiagnosticsResponse,
        dependencies=[Depends(verify_bearer_token)],
        tags=["System"],
    )
    async def get_system_diagnostics(
        instrument: str = Query(default="EUR/USD", min_length=3, max_length=20),
        timeframe: str = Query(default="1m", pattern="^(1m|5m|15m)$"),
        db: Session = Depends(get_db),
    ) -> SystemDiagnosticsResponse:
        if not INSTRUMENT_PATTERN.match(instrument):
            raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail="Invalid instrument format.")
        report = await SystemDiagnosticsEngine.run_diagnostics(
            db=db,
            connector=connector,
            settings=settings,
            instrument=instrument,
            timeframe=timeframe,
        )
        state = TradeExecutionEngine.get_or_create_state(db)
        report["live_readiness"]["current_mode"] = state.execution_mode
        return SystemDiagnosticsResponse(**report)

    @application.post(
        "/api/v1/trading/broker-dry-run",
        response_model=BrokerDryRunResponse,
        dependencies=[Depends(verify_bearer_token)],
        tags=["Safety"],
    )
    async def run_broker_dry_run(
        payload: BrokerDryRunRequest | None = None,
    ) -> BrokerDryRunResponse:
        target_instrument = payload.instrument if payload is not None else "EUR/USD"
        if not INSTRUMENT_PATTERN.match(target_instrument):
            raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail="Invalid instrument format.")
        report = await SystemDiagnosticsEngine.run_broker_dry_run(
            connector=connector,
            settings=settings,
            instrument=target_instrument,
        )
        return BrokerDryRunResponse(**report)

    @application.post(
        "/api/v1/auth/practice-login",
        response_model=PracticeSessionResponse,
        dependencies=[Depends(verify_bearer_token)],
        tags=["Authentication"],
    )
    async def practice_login(
        payload: PracticeLoginRequest,
        db: Session = Depends(get_db),
    ) -> PracticeSessionResponse:
        nonlocal connector
        email = payload.email.strip()
        if "@" not in email or "." not in email.split("@", 1)[-1]:
            raise HTTPException(
                status_code=status.HTTP_400_BAD_REQUEST,
                detail="Please enter a valid email address for Practice sign-in.",
            )
        if not payload.password.strip() and not (payload.two_factor_token and payload.otp_code):
            raise HTTPException(
                status_code=status.HTTP_400_BAD_REQUEST,
                detail="Password is required for IQ Option Practice account sign-in.",
            )

        t0 = time.perf_counter()
        practice_connector = IQOptionBrokerConnector(
            email=email,
            password=payload.password,
            balance_mode="PRACTICE",
            initial_balance=payload.reset_balance or 0.0,
            otp_code=(payload.otp_code or "").strip(),
            two_factor_token=(payload.two_factor_token or "").strip(),
        )
        try:
            await practice_connector.connect()
        except TwoFactorRequiredError as two_fa:
            latency_ms = round((time.perf_counter() - t0) * 1000.0, 2)
            return PracticeSessionResponse(
                authenticated=False,
                connected=False,
                email_masked=practice_connector.email_masked,
                account_type="PRACTICE",
                connector_name=practice_connector.name,
                balance=0.0,
                requires_2fa=True,
                two_factor_token=two_fa.token,
                two_factor_method=two_fa.method,
                latency_ms=latency_ms,
                market_price=0.0,
                simulation_locked=True,
                session_id="",
                status_detail=two_fa.detail,
                checked_at=datetime.now(timezone.utc),
            )
        except (IQOptionAuthError, ValueError) as exc:
            raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail=str(exc)) from exc
        except Exception as exc:
            raise HTTPException(
                status_code=status.HTTP_502_BAD_GATEWAY,
                detail=f"Unable to connect to IQ Option Practice servers: {exc}",
            ) from exc

        connector = practice_connector
        application.state.connector = practice_connector
        execution_engine.set_connector(practice_connector)
        application.state.practice_authenticated = True
        application.state.practice_email_masked = practice_connector.email_masked

        balance = await practice_connector.get_balance()
        market_price = 0.0
        try:
            tick = await practice_connector.get_market_data("EUR/USD")
            market_price = float(tick.get("price", 0.0))
        except Exception:
            market_price = 0.0

        # Keep execution strictly locked to SIMULATION / PRACTICE and sync real Practice balance
        state = TradeExecutionEngine.get_or_create_state(db)
        state.execution_mode = ExecutionMode.SIMULATION.value
        state.simulation_balance = balance
        db.commit()

        latency_ms = round((time.perf_counter() - t0) * 1000.0, 2)
        return PracticeSessionResponse(
            authenticated=True,
            connected=practice_connector.connected,
            email_masked=practice_connector.email_masked,
            account_type="PRACTICE",
            connector_name=practice_connector.name,
            balance=balance,
            balance_id=practice_connector.practice_balance_id,
            currency=practice_connector.currency,
            requires_2fa=False,
            latency_ms=latency_ms,
            market_price=market_price,
            simulation_locked=True,
            session_id=practice_connector.session_id,
            status_detail=(
                f"IQ Option Practice connected ({practice_connector.email_masked}, "
                f"Balance ID #{practice_connector.practice_balance_id}, {practice_connector.currency} {balance:,.2f})."
            ),
            checked_at=datetime.now(timezone.utc),
        )

    @application.get(
        "/api/v1/auth/practice-status",
        response_model=PracticeSessionResponse,
        dependencies=[Depends(verify_bearer_token)],
        tags=["Authentication"],
    )
    async def get_practice_status() -> PracticeSessionResponse:
        t0 = time.perf_counter()
        connected = bool(connector.connected)
        market_price = 0.0
        balance = 0.0
        if connected:
            try:
                balance = float(await connector.get_balance())
            except Exception:
                connected = False
            if connected:
                try:
                    tick = await connector.get_market_data("EUR/USD")
                    market_price = float(tick.get("price", 0.0))
                except Exception:
                    market_price = 0.0
        latency_ms = round((time.perf_counter() - t0) * 1000.0, 2)
        email_masked = (
            connector.email_masked
            if isinstance(connector, IQOptionBrokerConnector)
            else getattr(application.state, "practice_email_masked", "practice@local")
        )
        session_id = connector.session_id if isinstance(connector, IQOptionBrokerConnector) else ""
        balance_id = connector.practice_balance_id if isinstance(connector, IQOptionBrokerConnector) else None
        currency = connector.currency if isinstance(connector, IQOptionBrokerConnector) else "USD"
        authenticated = bool(getattr(application.state, "practice_authenticated", False) and connected)
        return PracticeSessionResponse(
            authenticated=authenticated,
            connected=connected,
            email_masked=email_masked,
            account_type="PRACTICE",
            connector_name=connector.name,
            balance=balance,
            balance_id=balance_id,
            currency=currency,
            latency_ms=latency_ms,
            market_price=market_price,
            simulation_locked=True,
            session_id=session_id,
            status_detail=(
                f"Practice connected ({connector.name}, {currency} {balance:,.2f})."
                if authenticated
                else "No active IQ Option Practice login; default simulation connector active."
            ),
            checked_at=datetime.now(timezone.utc),
        )

    @application.post(
        "/api/v1/auth/practice-logout",
        response_model=PracticeSessionResponse,
        dependencies=[Depends(verify_bearer_token)],
        tags=["Authentication"],
    )
    async def practice_logout(db: Session = Depends(get_db)) -> PracticeSessionResponse:
        nonlocal connector
        try:
            if isinstance(connector, IQOptionBrokerConnector):
                await connector.disconnect()
        except Exception:
            pass
        fallback = SimulationConnector(initial_balance=10000.0)
        connector = fallback
        application.state.connector = fallback
        execution_engine.set_connector(fallback)
        application.state.practice_authenticated = False
        application.state.practice_email_masked = "practice@local"

        state = TradeExecutionEngine.get_or_create_state(db)
        state.execution_mode = ExecutionMode.SIMULATION.value
        db.commit()

        return PracticeSessionResponse(
            authenticated=False,
            connected=fallback.connected,
            email_masked="practice@local",
            account_type="PRACTICE",
            connector_name=fallback.name,
            balance=await fallback.get_balance(),
            latency_ms=0.5,
            market_price=0.0,
            simulation_locked=True,
            session_id="",
            status_detail="Signed out of Practice Broker session; reverted to local SimulationConnector.",
            checked_at=datetime.now(timezone.utc),
        )

    @application.websocket("/ws/market/{instrument:path}")
    async def market_stream(
        websocket: WebSocket,
        instrument: str,
        timeframe: str = Query(default="1m"),
    ) -> None:
        expected_token = settings.api_bearer_token.strip()
        if expected_token:
            auth_header = websocket.headers.get("authorization", "")
            token = auth_header[7:].strip() if auth_header.lower().startswith("bearer ") else ""
            if not token or not hmac.compare_digest(token.encode("utf-8"), expected_token.encode("utf-8")):
                await websocket.close(code=status.WS_1008_POLICY_VIOLATION)
                return

        if not INSTRUMENT_PATTERN.match(instrument) or not TIMEFRAME_PATTERN.match(timeframe):
            await websocket.close(code=status.WS_1008_POLICY_VIOLATION)
            return

        if isinstance(connector, CripsyPracticeConnector):
            try:
                await connector.get_balance_snapshot()
                assets = await connector.get_assets()
                selected = next((item for item in assets if item["symbol"] == instrument), None)
                if selected is None or selected["status"] != "Open":
                    await websocket.close(code=status.WS_1008_POLICY_VIOLATION)
                    return
            except Exception:
                await websocket.close(code=status.WS_1011_INTERNAL_ERROR)
                return

            await websocket.accept()
            last_tick_at = 0
            last_tick_key = None
            last_heartbeat = asyncio.get_running_loop().time()
            try:
                while True:
                    # Cripsy ticks are collected in short bounded windows. Each returned
                    # native tick is forwarded unchanged; no candle or payout is fabricated.
                    ticks = await connector.get_ticks(instrument=instrument, seconds=0.5)
                    sent_any = False
                    for tick in ticks:
                        tick_at = int(tick["at_ms"])
                        tick_key = (tick_at, tick["price"], tick.get("bid"), tick.get("ask"))
                        if tick_at < last_tick_at or tick_key == last_tick_key:
                            continue
                        await websocket.send_json({
                            "type": "cripsy_tick",
                            "source": "CRIPSY_NATIVE",
                            "account_type": "PRACTICE",
                            "instrument": instrument,
                            "tick": tick,
                        })
                        last_tick_at = tick_at
                        last_tick_key = tick_key
                        sent_any = True
                    now = asyncio.get_running_loop().time()
                    if now - last_heartbeat >= 10.0:
                        await websocket.send_json({
                            "type": "cripsy_heartbeat",
                            "source": "CRIPSY_NATIVE",
                            "account_type": "PRACTICE",
                            "instrument": instrument,
                        })
                        last_heartbeat = now
                    if not sent_any:
                        await asyncio.sleep(0.1)
            except WebSocketDisconnect:
                return
            except (ConnectionError, PermissionError):
                await websocket.close(code=status.WS_1011_INTERNAL_ERROR, reason="Practice session unavailable")
                return
            except Exception:
                await websocket.close(code=status.WS_1011_INTERNAL_ERROR, reason="Native market stream failed")
                return

        await websocket.accept()
        try:
            while True:
                candles = await connector.get_candles(instrument=instrument, timeframe=timeframe, limit=2)
                latest = candles[-1]
                payout = INSTRUMENT_SPECS.get(instrument, INSTRUMENT_SPECS["EUR/USD"])["payout"]
                await websocket.send_json(
                    {
                        "type": "tick",
                        "instrument": instrument,
                        "timeframe": timeframe,
                        "payout_rate": payout,
                        "candle": latest,
                    }
                )
                await asyncio.sleep(1.2)
        except WebSocketDisconnect:
            return

    def _is_ws_authorized(websocket: WebSocket) -> bool:
        expected_token = settings.api_bearer_token.strip()
        if not expected_token:
            return True
        auth_header = websocket.headers.get("authorization", "")
        token = auth_header[7:].strip() if auth_header.lower().startswith("bearer ") else ""
        return bool(token and hmac.compare_digest(token.encode("utf-8"), expected_token.encode("utf-8")))

    def _open_ws_db() -> tuple[Session, object]:
        provider = application.dependency_overrides.get(get_db, get_db)
        gen = provider()
        return next(gen), gen

    @application.websocket("/ws/signals")
    async def signals_stream(
        websocket: WebSocket,
        instrument: str = Query(default="EUR/USD"),
        timeframe: str = Query(default="1m"),
    ) -> None:
        if not _is_ws_authorized(websocket):
            await websocket.close(code=status.WS_1008_POLICY_VIOLATION)
            return
        if not INSTRUMENT_PATTERN.match(instrument) or not TIMEFRAME_PATTERN.match(timeframe):
            await websocket.close(code=status.WS_1008_POLICY_VIOLATION)
            return

        await websocket.accept()
        try:
            while True:
                candles = await connector.get_candles(instrument=instrument, timeframe=timeframe, limit=80)
                active = replace(strategy_engine.get_active_strategy(), instrument=instrument, timeframe=timeframe)
                snap = TechnicalAnalysisEngine.analyze(candles, active)
                db, gen = _open_ws_db()
                try:
                    report = strategy_engine.build_report(candles=candles, current_regime=snap.regime)
                    sig = ml_inference.infer_signal(
                        db=db,
                        instrument=instrument,
                        timeframe=timeframe,
                        candles_1m=candles,
                        snapshot_1m=snap,
                        mtf_report=None,
                        strategy=active,
                    )
                finally:
                    gen.close()

                await websocket.send_json(
                    {
                        "type": "signal",
                        "instrument": instrument,
                        "timeframe": timeframe,
                        "selected_strategy_id": report.selected_strategy_id,
                        "selected_strategy_name": report.selected_strategy_name,
                        "signal": SignalResponse.from_domain(sig).model_dump(mode="json"),
                    }
                )
                await asyncio.sleep(2.5)
        except WebSocketDisconnect:
            return

    @application.websocket("/ws/system")
    async def system_stream(websocket: WebSocket) -> None:
        if not _is_ws_authorized(websocket):
            await websocket.close(code=status.WS_1008_POLICY_VIOLATION)
            return

        await websocket.accept()
        try:
            while True:
                db, gen = _open_ws_db()
                try:
                    state = TradeExecutionEngine.get_or_create_state(db)
                    policy = TradeExecutionEngine.get_or_create_policy(db)
                    unresolved = TradeExecutionEngine.count_unresolved_orders(db)
                    mode_val = state.execution_mode
                    emergency = policy.emergency_stopped
                    active_ml = (
                        db.query(ModelRegistryModel)
                        .filter(ModelRegistryModel.status == "ACTIVE")
                        .order_by(ModelRegistryModel.promoted_at.desc())
                        .first()
                    )
                    drift_status = (active_ml.drift_status if active_ml is not None else "HEALTHY") or "HEALTHY"
                    drift_score = float(active_ml.drift_score) if active_ml is not None else 0.0
                    drift_notes = (active_ml.drift_notes if active_ml is not None else "") or ""
                finally:
                    gen.close()

                await websocket.send_json(
                    {
                        "type": "system",
                        "execution_mode": mode_val,
                        "connector": connector.name,
                        "connector_connected": connector.connected,
                        "live_authorized": bool(connector.live_authorized and settings.allow_live_trading),
                        "emergency_stopped": emergency,
                        "unresolved_orders_count": unresolved,
                        "selected_strategy_id": strategy_engine.selected_strategy_id,
                        "auto_select_strategy": strategy_engine.auto_select_enabled,
                        "active_model_drift_status": drift_status,
                        "active_model_drift_score": drift_score,
                        "active_model_drift_notes": drift_notes,
                    }
                )
                await asyncio.sleep(3.0)
        except WebSocketDisconnect:
            return

    return application


app = create_app()
