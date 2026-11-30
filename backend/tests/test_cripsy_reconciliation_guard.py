import asyncio
import unittest
from datetime import datetime, timezone

from sqlalchemy import create_engine
from sqlalchemy.orm import sessionmaker

from app.database import Base
from app.domain import OrderLifecycleState, TradeStatus
from app.engines.execution_engine import TradeExecutionEngine
from app.models import OrderRecordModel


class FakeCripsyPracticeConnector:
    name = "Cripsy Native IQ Option Practice"
    connected = True
    live_authorized = False

    def __init__(self, lookup_error=None):
        self.lookup_error = lookup_error
        self.lookup_calls = []

    def get_capabilities(self):
        return ["DEMO_ORDERS"]

    async def reconcile_order(self, order_id, correlation_id=None):
        self.lookup_calls.append(order_id)
        if self.lookup_error:
            raise self.lookup_error
        raise AssertionError("Unexpected broker lookup")

    async def get_balance(self):
        return 1000.0


class CripsyReconciliationGuardTests(unittest.TestCase):
    def setUp(self):
        self.engine = create_engine("sqlite:///:memory:", future=True)
        Base.metadata.create_all(bind=self.engine)
        self.Session = sessionmaker(bind=self.engine, expire_on_commit=False)
        self.db = self.Session()

    def tearDown(self):
        self.db.close()
        self.engine.dispose()

    def add_order(self, broker_order_id=None):
        record = OrderRecordModel(
            order_id="ord_local_001",
            idempotency_key="idem_001",
            correlation_id="corr_001",
            broker_order_id=broker_order_id,
            instrument="EURUSD-OTC",
            timeframe="1m",
            direction="CALL",
            mode="DEMO",
            amount=2.0,
            payout_rate=0.87,
            expiry_seconds=60,
            entry_price=1.15,
            exit_price=0.0,
            status=TradeStatus.UNKNOWN.value,
            lifecycle_state=OrderLifecycleState.UNKNOWN.value,
            date_key=datetime.now(timezone.utc).strftime("%Y-%m-%d"),
        )
        self.db.add(record)
        self.db.commit()
        return record

    def test_missing_broker_id_remains_unknown_without_lookup(self):
        connector = FakeCripsyPracticeConnector()
        record = self.add_order(broker_order_id=None)
        engine = TradeExecutionEngine(connector, allow_live_trading=False)

        result = asyncio.run(engine.reconcile_unresolved_orders(self.db))

        self.db.refresh(record)
        self.assertEqual(result.unknown_count, 1)
        self.assertEqual(record.lifecycle_state, OrderLifecycleState.UNKNOWN.value)
        self.assertEqual(record.status, TradeStatus.UNKNOWN.value)
        self.assertIsNone(record.reconciled_at)
        self.assertEqual(connector.lookup_calls, [])
        self.assertIn("Broker Order ID was not received", record.error_detail)

    def test_cripsy_lookup_key_error_remains_unknown(self):
        connector = FakeCripsyPracticeConnector(lookup_error=KeyError("not indexed yet"))
        record = self.add_order(broker_order_id="broker_123")
        engine = TradeExecutionEngine(connector, allow_live_trading=False)

        result = asyncio.run(engine.reconcile_unresolved_orders(self.db))

        self.db.refresh(record)
        self.assertEqual(result.unknown_count, 1)
        self.assertEqual(result.failed_count, 0)
        self.assertEqual(record.lifecycle_state, OrderLifecycleState.UNKNOWN.value)
        self.assertEqual(record.status, TradeStatus.UNKNOWN.value)
        self.assertIsNone(record.reconciled_at)
        self.assertEqual(connector.lookup_calls, ["broker_123"])
        self.assertIn("lookup is inconclusive", record.error_detail)


if __name__ == "__main__":
    unittest.main()
