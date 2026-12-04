package com.example.model

enum class ExecutionMode(val label: String) {
    SIMULATION("SIMULATION"),
    DEMO("DEMO"),
    LIVE("LIVE");

    companion object {
        fun safeValueOf(raw: String?): ExecutionMode =
            entries.firstOrNull { it.name == raw } ?: SIMULATION
    }
}

enum class ExecutionSource(val label: String, val badgeText: String) {
    MANUAL("Manual", "MANUAL"),
    AUTO_PRACTICE("Auto-Trade (Practice)", "AUTO"),
    CLI("Terminal CLI", "CLI");

    val isAuto: Boolean
        get() = this == AUTO_PRACTICE

    companion object {
        fun safeValueOf(raw: String?): ExecutionSource =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: MANUAL
    }
}

enum class TradeDirection {
    CALL, PUT, NO_TRADE;

    companion object {
        fun safeValueOf(raw: String?): TradeDirection =
            entries.firstOrNull { it.name == raw } ?: NO_TRADE
    }
}

enum class TradeStatus {
    OPEN, WON, LOST, REJECTED, CANCELLED, PENDING, FAILED, UNKNOWN;

    companion object {
        fun safeValueOf(raw: String?): TradeStatus =
            entries.firstOrNull { it.name == raw } ?: OPEN

        fun toNormalizedStatus(raw: String?): String = when (safeValueOf(raw)) {
            WON -> WON.name
            LOST -> LOST.name
            REJECTED -> REJECTED.name
            CANCELLED, FAILED -> CANCELLED.name
            OPEN, PENDING, UNKNOWN -> OPEN.name
        }
    }
}

enum class OrderLifecycleState(val labelTh: String) {
    CREATED("สร้างคำสั่ง"),
    VALIDATED("ผ่านการตรวจสอบ"),
    AUTHORIZED("ยืนยันสิทธิ์แล้ว"),
    SUBMITTED("ส่งเข้า Broker แล้ว"),
    ACCEPTED("Broker รับคำสั่งแล้ว"),
    PENDING("รอผลปิดออเดอร์"),
    SETTLED("ปิดบัญชีแล้ว"),
    REJECTED("ถูกปฏิเสธ"),
    FAILED("ส่งคำสั่งล้มเหลว"),
    UNKNOWN("ไม่ทราบสถานะ (ห้ามยิงซ้ำ)");

    val isUnresolved: Boolean
        get() = this == PENDING || this == UNKNOWN

    companion object {
        fun safeValueOf(raw: String?): OrderLifecycleState =
            entries.firstOrNull { it.name == raw } ?: CREATED
    }
}

enum class Timeframe(val code: String, val defaultExpirySec: Int) {
    M1("1m", 60),
    M5("5m", 300),
    M15("15m", 900);

    companion object {
        fun fromCode(code: String?): Timeframe =
            entries.firstOrNull { it.code == code } ?: M1
    }
}

enum class TradingInvestmentMode(val code: String, val labelTh: String, val description: String) {
    BLITZ("BLITZ", "Blitz (30s-60s)", "การลงทุนระยะสั้นพิเศษ รวดเร็วสูง เหมาะกับตลาดผันผวน"),
    BINARY("BINARY", "Binary Options", "ออปชันมาตรฐาน กำหนดเวลาหมดอายุชัดเจน"),
    DIGITAL("DIGITAL", "Digital Options", "ออปชันพรีเมียม สไตรค์ไพรซ์ยืดหยุ่น กำไรสูง"),
    FUTURE("FUTURE", "FX / CFD / Futures", "สัญญาซื้อขายล่วงหน้าและฟอเร็กซ์ระยะกลางถึงยาว");

    companion object {
        fun safeValueOf(raw: String?): TradingInvestmentMode =
            entries.firstOrNull { it.name == raw || it.code == raw } ?: BINARY
    }
}

enum class MarketRegime(val labelTh: String) {
    TRENDING_UP("แนวโน้มขาขึ้น"),
    TRENDING_DOWN("แนวโน้มขาลง"),
    RANGING("แกว่งตัวในกรอบ"),
    HIGH_VOLATILITY("ผันผวนสูง"),
    STRONG_TREND("เทรนด์แข็งแกร่ง"),
    WEAK_TREND("เทรนด์อ่อนตัว"),
    SIDEWAYS("แกว่งออกข้าง"),
    LOW_VOLATILITY("ผันผวนต่ำ"),
    BREAKOUT("ทะลุกรอบราคา"),
    REVERSAL("กลับตัวระยะสั้น"),
    UNKNOWN("ยังไม่ชัดเจน");

    companion object {
        fun safeValueOf(raw: String?): MarketRegime =
            entries.firstOrNull { it.name == raw } ?: SIDEWAYS
    }
}

data class UserProfile(
    val id: String = "",
    val userId: String = "local_trader",
    val displayName: String = "Local Trader",
    val email: String? = null,
    val executionMode: String = ExecutionMode.SIMULATION.name,
    val simulationBalance: Double = 10000.0,
    val lastSavedAtMillis: Long? = null,
    val createdAtMillis: Long = 0L,
    val updatedAtMillis: Long = 0L
)

data class StrategyConfig(
    val id: String = "default_ema_rsi",
    val userId: String = "local_trader",
    val name: String = "EMA-RSI Momentum",
    val instrument: String = "EUR/USD",
    val timeframe: String = "1m",
    val tradeAmount: Double = 25.0,
    val expirySeconds: Int = 60,
    val rsiPeriod: Int = 14,
    val rsiOversold: Int = 30,
    val rsiOverbought: Int = 70,
    val emaFast: Int = 9,
    val emaSlow: Int = 21,
    val macdFast: Int = 12,
    val macdSlow: Int = 26,
    val macdSignal: Int = 9,
    val bbPeriod: Int = 20,
    val bbStdDev: Double = 2.0,
    val minConfidence: Int = 65,
    val active: Boolean = true,
    val createdAtMillis: Long = 0L,
    val updatedAtMillis: Long = 0L
)

data class RiskPolicy(
    val id: String = "default",
    val userId: String = "local_trader",
    val maxTradeAmount: Double = 100.0,
    val maxDailyLoss: Double = 250.0,
    val maxDrawdown: Double = 350.0,
    val maxConsecutiveLosses: Int = 3,
    val maxDailyTrades: Int = 30,
    val maxPortfolioExposure: Double = 500.0,
    val cooldownMinutes: Int = 15,
    val emergencyStopped: Boolean = false,
    val autoTradeEnabled: Boolean = false,
    val createdAtMillis: Long = 0L,
    val updatedAtMillis: Long = 0L
)

data class TradeRecord(
    val id: String = "",
    val userId: String = "local_trader",
    val instrument: String = "EUR/USD",
    val timeframe: String = "1m",
    val direction: String = TradeDirection.CALL.name,
    val mode: String = ExecutionMode.SIMULATION.name,
    val amount: Double = 25.0,
    val payoutRate: Double = 0.85,
    val entryPrice: Double = 1.0,
    val exitPrice: Double = 0.0,
    val status: String = TradeStatus.OPEN.name,
    val pnl: Double = 0.0,
    val strategyName: String = "EMA-RSI Momentum",
    val marketRegime: String = "UNKNOWN",
    val confidenceScore: Int = 70,
    val calibratedProbability: Double = 0.62,
    val explanation: String = "",
    val createdAtMillis: Long = System.currentTimeMillis(),
    val updatedAtMillis: Long = System.currentTimeMillis(),
    val executionSource: String = ExecutionSource.MANUAL.name
)

data class DailyPnLSummary(
    val id: String = "",
    val userId: String = "local_trader",
    val dateKey: String = "",
    val totalTrades: Int = 0,
    val wins: Int = 0,
    val losses: Int = 0,
    val netPnl: Double = 0.0,
    val consecutiveLosses: Int = 0,
    val peakDrawdown: Double = 0.0,
    val createdAtMillis: Long = 0L,
    val updatedAtMillis: Long = 0L
) {
    val winRate: Double
        get() = if (totalTrades > 0) (wins.toDouble() / totalTrades.toDouble()) * 100.0 else 0.0
}

data class Candle(
    val timestampMillis: Long,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val volume: Double = 0.0
)

data class TechnicalSnapshot(
    val rsi: Double,
    val macdLine: Double,
    val macdSignal: Double,
    val macdHistogram: Double,
    val emaFast: Double,
    val emaSlow: Double,
    val bbUpper: Double,
    val bbMiddle: Double,
    val bbLower: Double,
    val atr: Double,
    val volatilityPct: Double,
    val trendStrength: Double,
    val supportLevel: Double,
    val resistanceLevel: Double,
    val candlestickPattern: String,
    val regime: MarketRegime,
    val emaFastSeries: List<Double> = emptyList(),
    val emaSlowSeries: List<Double> = emptyList(),
    val bbUpperSeries: List<Double> = emptyList(),
    val bbLowerSeries: List<Double> = emptyList(),
    val rsiSeries: List<Double> = emptyList(),
    val macdHistSeries: List<Double> = emptyList(),
    val vwapSeries: List<Double> = emptyList(),
    val stochKSeries: List<Double> = emptyList(),
    val stochDSeries: List<Double> = emptyList(),
    val adx: Double = 0.0,
    val plusDi: Double = 0.0,
    val minusDi: Double = 0.0,
    val stochasticK: Double = 50.0,
    val stochasticD: Double = 50.0,
    val vwap: Double = 0.0,
    val vwapReliable: Boolean = false
)

data class SignalAnalysis(
    val instrument: String,
    val timeframe: String,
    val direction: TradeDirection,
    val calibratedProbability: Double,
    val confidenceScore: Int,
    val supportingEvidence: List<String>,
    val contradictingEvidence: List<String>,
    val regime: MarketRegime,
    val riskAssessment: String,
    val explanation: String,
    val expiresAtMillis: Long,
    val sourceLabel: String = "Local Heuristic"
)

enum class AlignmentState(val labelTh: String) {
    ALIGNED_BULLISH("ทุกกรอบเวลาหนุนขาขึ้น"),
    ALIGNED_BEARISH("ทุกกรอบเวลาหนุนขาลง"),
    MIXED("กรอบเวลายังผสม / รอยืนยัน"),
    CONFLICTING("สัญญาณข้ามกรอบเวลาขัดแย้ง");

    companion object {
        fun safeValueOf(raw: String?): AlignmentState = when (raw?.uppercase()) {
            "ALIGNED_BULLISH" -> ALIGNED_BULLISH
            "ALIGNED_BEARISH" -> ALIGNED_BEARISH
            "CONFLICTING", "CONFLICT" -> CONFLICTING
            "MIXED", "NEUTRAL" -> MIXED
            else -> MIXED
        }
    }
}

enum class StreamTransportMode(val label: String) {
    LOCAL_SIMULATION("Built-in Sim"),
    IQ_OPTION_WS("IQ Option WS Live"),
    FASTAPI_REST("FastAPI REST"),
    FASTAPI_WEBSOCKET("FastAPI WS Live")
}

data class DataQualitySummary(
    val valid: Boolean = true,
    val reason: String = "Passed OHLCV validation",
    val candleCount: Int = 0,
    val gapCount: Int = 0,
    val outlierCount: Int = 0,
    val duplicateCount: Int = 0
)

data class TimeframeIntelligenceSummary(
    val timeframe: String,
    val trendBias: TradeDirection,
    val regime: MarketRegime,
    val rsi: Double,
    val emaFast: Double,
    val emaSlow: Double,
    val smaFast: Double,
    val smaSlow: Double,
    val macdHistogram: Double,
    val trendStrength: Double,
    val latestClose: Double
)

data class MultiTimeframeReport(
    val instrument: String,
    val primaryTimeframe: String,
    val alignmentState: AlignmentState,
    val alignmentScore: Int,
    val higherTfBias: TradeDirection,
    val timeframeSummaries: List<TimeframeIntelligenceSummary>,
    val alignmentNotes: List<String>
)

data class ReplaySessionState(
    val active: Boolean = false,
    val sessionId: String = "",
    val instrument: String = "EUR/USD",
    val timeframe: String = "1m",
    val cursorIndex: Int = 0,
    val totalBars: Int = 0,
    val cursorTimestamp: Long = 0L,
    val isBackendBacked: Boolean = false
)

enum class DriftStatus(val labelTh: String) {
    HEALTHY("ปกติ"),
    WARNING("เฝ้าระวัง Drift"),
    DRIFT_DETECTED("พบ Drift / ประสิทธิภาพลดลง");

    companion object {
        fun safeValueOf(raw: String?): DriftStatus =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: HEALTHY
    }
}

data class MlModelSummary(
    val modelId: String,
    val instrument: String,
    val timeframe: String,
    val algorithm: String,
    val status: String,
    val trainSamples: Int,
    val validationSamples: Int,
    val testSamples: Int,
    val outOfSampleAccuracy: Double,
    val brierScore: Double,
    val logLoss: Double,
    val ece: Double,
    val simulatedTrades: Int,
    val simulatedWinRate: Double,
    val simulatedNetPnl: Double,
    val validationNotes: String,
    val createdAt: String = "",
    val promotedAt: String? = null,
    val isActive: Boolean = false,
    val datasetVersion: String = "ds_v2_unknown",
    val featureCount: Int = 17,
    val driftStatus: DriftStatus = DriftStatus.HEALTHY,
    val driftScore: Double = 0.0,
    val liveSettledTrades: Int = 0,
    val liveWinRate: Double = 0.0,
    val driftNotes: String = "",
    val lastDriftCheckedAt: String? = null,
    val rolledBackFromModelId: String? = null
)

data class MlDriftReport(
    val modelId: String,
    val driftStatus: DriftStatus,
    val driftScore: Double,
    val featureDriftScore: Double,
    val driftedFeatures: List<String>,
    val liveSettledTrades: Int,
    val liveWinRate: Double,
    val baselineWinRate: Double,
    val winRateDrop: Double,
    val driftNotes: String,
    val recommendRollback: Boolean,
    val checkedAt: String = ""
)

data class BackendOrderSummary(
    val orderId: String,
    val correlationId: String,
    val brokerOrderId: String? = null,
    val status: String,
    val lifecycleState: OrderLifecycleState,
    val settlementOutcome: String? = null,
    val entryPrice: Double = 0.0,
    val exitPrice: Double = 0.0,
    val pnl: Double = 0.0,
    val requiresReconciliation: Boolean = false,
    val message: String = "",
    val executionSource: String = ExecutionSource.MANUAL.name
)

data class OrderLifecycleEvent(
    val eventId: String,
    val orderId: String,
    val correlationId: String,
    val fromState: String?,
    val toState: String,
    val detail: String,
    val createdAt: String
)

data class ReconcileSummary(
    val checkedCount: Int,
    val settledCount: Int,
    val pendingCount: Int,
    val unknownCount: Int,
    val failedCount: Int,
    val message: String
)

data class RiskValidationResult(
    val allowed: Boolean,
    val reason: String,
    val remainingDailyTrades: Int,
    val remainingLossBudget: Double
)

enum class ExecutionStage(val stepNumber: Int, val titleTh: String) {
    IDLE(0, "พร้อมวิเคราะห์"),
    MARKET_DATA(1, "รับข้อมูลตลาด"),
    DATA_VALIDATION(2, "ตรวจสอบความสมบูรณ์ข้อมูล"),
    MARKET_ANALYSIS(3, "วิเคราะห์กราฟเทคนิค"),
    AI_SIGNAL(4, "คำนวณสัญญาณ AI"),
    STRATEGY_VALIDATION(5, "ตรวจสอบเงื่อนไขกลยุทธ์"),
    RISK_VALIDATION(6, "ตรวจสอบ Risk Guard"),
    EXECUTION_AUTH(7, "ยืนยันสิทธิ์ส่งคำสั่ง"),
    ORDER_SUBMISSION(8, "ส่งคำสั่งซื้อขาย"),
    RESULT_VERIFICATION(9, "รอผลปิดออเดอร์"),
    TRADE_LOGGING(10, "บันทึกประวัติลง SQLite (Local)"),
    PERFORMANCE_EVAL(11, "ประเมินผลและแจ้งเตือน")
}

data class IntegrationSettings(
    val backendBaseUrl: String = "",
    val backendWsUrl: String = "",
    val telegramChatId: String = "",
    val notifyOnSignal: Boolean = true,
    val notifyOnTradeResult: Boolean = true,
    val notifyOnRiskStop: Boolean = true,
    val notifyDailySummary: Boolean = true,
    val enableLocalNotifications: Boolean = true,
    val hasBackendToken: Boolean = false,
    val hasTelegramToken: Boolean = false
)

data class BackendHealthState(
    val connected: Boolean = false,
    val checking: Boolean = false,
    val connectorName: String = "Local Simulation Engine",
    val supportedCapabilities: List<String> = listOf("SIMULATION_STREAM", "TECHNICAL_ANALYSIS", "PAPER_ORDERS"),
    val liveAuthorized: Boolean = false,
    val statusMessage: String = "โหมดจำลองในเครื่องพร้อมใช้งาน"
)

data class InstrumentSpec(
    val symbol: String,
    val category: String,
    val basePrice: Double,
    val volatility: Double,
    val payoutRate: Double,
    val decimals: Int
)

val SUPPORTED_INSTRUMENTS = listOf(
    InstrumentSpec("EUR/USD", "Forex", 1.08450, 0.00045, 0.85, 5),
    InstrumentSpec("EUR/USD-OTC", "OTC", 1.08450, 0.00050, 0.87, 5),
    InstrumentSpec("GBP/USD", "Forex", 1.26820, 0.00060, 0.84, 5),
    InstrumentSpec("GBP/USD-OTC", "OTC", 1.26820, 0.00065, 0.86, 5),
    InstrumentSpec("USD/JPY", "Forex", 153.420, 0.075, 0.83, 3),
    InstrumentSpec("USD/JPY-OTC", "OTC", 153.420, 0.080, 0.85, 3),
    InstrumentSpec("BTC/USD", "Crypto", 94250.0, 145.0, 0.80, 2),
    InstrumentSpec("XAU/USD", "Commodity", 2642.50, 1.85, 0.82, 2),
    InstrumentSpec("XAU/USD-OTC", "OTC", 2642.50, 1.95, 0.85, 2)
)

enum class StrategyHealthStatus(val labelTh: String) {
    OPTIMAL("เหมาะกับตลาด (Optimal)"),
    WARMING("กำลังเก็บตัวอย่าง (Warming)"),
    DEGRADED("ประสิทธิภาพลดลง (Degraded)");

    companion object {
        fun safeValueOf(raw: String?): StrategyHealthStatus =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: WARMING
    }
}

enum class AutoTradeGuardStatus(val labelTh: String) {
    DISARMED("ปิดใช้งาน"),
    ARMED("พร้อมเทรดอัตโนมัติ (Practice)"),
    WAIT_SIGNAL("รอสัญญาณผ่านเกณฑ์"),
    COOLDOWN("พักรอจังหวะถัดไป"),
    RISK_BLOCKED("ถูกบล็อกโดย Risk Guard")
}

data class AutoTradeGuardState(
    val status: AutoTradeGuardStatus = AutoTradeGuardStatus.DISARMED,
    val reason: String = "โหมด Auto-Trade ปิดอยู่",
    val activeStrategyName: String = "Market Regime Adaptive",
    val practiceLocked: Boolean = true,
    val minProbabilityFloor: Double = 0.56,
    val maxConcurrentAutoTrades: Int = 1,
    val recommendedStake: Double = 25.0,
    val cooldownRemainingSec: Long = 0L,
    val todayAutoTradesCount: Int = 0,
    val lastAutoOrderAtMillis: Long = 0L,
    val dailyLossUsed: Double = 0.0,
    val drawdownUsed: Double = 0.0
)

data class StrategyModuleSummary(
    val strategyId: String,
    val name: String,
    val description: String,
    val targetRegimes: List<String>,
    val entryConditions: String,
    val exitConditions: String,
    val riskParameters: String,
    val winRate: Double,
    val profitFactor: Double,
    val maxDrawdown: Double,
    val sampleCount: Int,
    val expectedValue: Double,
    val regimeFitScore: Double,
    val selectionScore: Double,
    val selected: Boolean,
    val defaultConfig: StrategyConfig,
    val bayesianExpectedValue: Double = expectedValue,
    val empiricalSettledTrades: Int = 0,
    val empiricalWinRate: Double = winRate,
    val regimeEmpiricalTrades: Int = 0,
    val regimeEmpiricalWinRate: Double = winRate,
    val healthStatus: StrategyHealthStatus = StrategyHealthStatus.WARMING
)

data class StrategySelectionReport(
    val selectedStrategyId: String,
    val selectedStrategyName: String,
    val autoSelected: Boolean,
    val currentRegime: MarketRegime,
    val selectionReason: String,
    val strategies: List<StrategyModuleSummary>
)

data class WebSocketConnectionState(
    val marketConnected: Boolean = false,
    val signalConnected: Boolean = false,
    val systemConnected: Boolean = false,
    val reconnectAttempt: Int = 0,
    val isFallbackPolling: Boolean = false,
    val lastError: String? = null
)

data class LocalDatabaseStats(
    val databaseName: String = "iq_trading_local_cache.db",
    val totalTrades: Int = 0,
    val totalCachedCandles: Int = 0,
    val totalStrategies: Int = 0,
    val totalDailySummaries: Int = 0,
    val lastSavedAtMillis: Long? = null
)

data class PerformanceBreakdownRow(
    val label: String,
    val totalTrades: Int,
    val wins: Int,
    val losses: Int,
    val winRatePct: Double,
    val netPnl: Double,
    val profitFactor: Double
)

data class ModePerformanceSummary(
    val mode: String = "SIMULATION",
    val totalTrades: Int = 0,
    val wins: Int = 0,
    val losses: Int = 0,
    val winRatePct: Double = 0.0,
    val netPnl: Double = 0.0,
    val grossProfit: Double = 0.0,
    val grossLoss: Double = 0.0,
    val profitFactor: Double = 0.0,
    val averageReturnPct: Double = 0.0,
    val maxDrawdown: Double = 0.0,
    val maxConsecutiveWins: Int = 0,
    val maxConsecutiveLosses: Int = 0,
    val expectancy: Double = 0.0
)

data class PerformanceAnalyticsReport(
    val modeFilter: String = "SIMULATION",
    val originFilter: String = "ALL",
    val simulationSummary: ModePerformanceSummary = ModePerformanceSummary("SIMULATION"),
    val liveSummary: ModePerformanceSummary = ModePerformanceSummary("LIVE"),
    val activeSummary: ModePerformanceSummary = ModePerformanceSummary("SIMULATION"),
    val autoTradeSummary: ModePerformanceSummary = ModePerformanceSummary("AUTO_PRACTICE"),
    val manualTradeSummary: ModePerformanceSummary = ModePerformanceSummary("MANUAL"),
    val byStrategy: List<PerformanceBreakdownRow> = emptyList(),
    val byRegime: List<PerformanceBreakdownRow> = emptyList(),
    val byAsset: List<PerformanceBreakdownRow> = emptyList(),
    val byTimeframe: List<PerformanceBreakdownRow> = emptyList(),
    val autoByRegime: List<PerformanceBreakdownRow> = emptyList(),
    val bestAutoRegime: PerformanceBreakdownRow? = null,
    val worstAutoRegime: PerformanceBreakdownRow? = null,
    val recentAutoTrades: List<TradeRecord> = emptyList()
)

data class BacktestTradeSample(
    val timestampMillis: Long,
    val direction: String,
    val entryPrice: Double,
    val exitPrice: Double,
    val pnl: Double,
    val status: String,
    val marketRegime: String,
    val strategyName: String
)

data class BacktestReport(
    val instrument: String,
    val timeframe: String,
    val strategyId: String,
    val strategyName: String,
    val barsEvaluated: Int,
    val totalTrades: Int,
    val wins: Int,
    val losses: Int,
    val winRatePct: Double,
    val netPnl: Double,
    val grossProfit: Double,
    val grossLoss: Double,
    val profitFactor: Double,
    val maxDrawdown: Double,
    val expectancy: Double,
    val equityCurve: List<Double>,
    val simulatedTrades: List<BacktestTradeSample>,
    val sourceLabel: String = "Local Walk-Forward"
)

enum class DiagnosticCheckStatus(val label: String) {
    PASS("PASS"),
    WARN("WARN"),
    FAIL("FAIL");

    companion object {
        fun safeValueOf(raw: String?): DiagnosticCheckStatus = when (raw?.uppercase()) {
            "PASS" -> PASS
            "FAIL" -> FAIL
            else -> WARN
        }
    }
}

data class DiagnosticCheckItem(
    val checkId: String,
    val title: String,
    val status: DiagnosticCheckStatus,
    val detail: String
)

data class LiveReadinessGateItem(
    val gateId: String,
    val stepNumber: Int,
    val title: String,
    val passed: Boolean,
    val detail: String
)

data class LiveReadinessReport(
    val prerequisitesReady: Boolean = false,
    val overallReady: Boolean = false,
    val currentMode: ExecutionMode = ExecutionMode.SIMULATION,
    val gates: List<LiveReadinessGateItem> = emptyList(),
    val blockingReasons: List<String> = emptyList(),
    val evaluatedAtMillis: Long = System.currentTimeMillis()
)

data class SystemDiagnosticsReport(
    val overallStatus: DiagnosticCheckStatus = DiagnosticCheckStatus.WARN,
    val connectorName: String = "Local Simulation Engine",
    val connectorConnected: Boolean = true,
    val checks: List<DiagnosticCheckItem> = emptyList(),
    val liveReadiness: LiveReadinessReport = LiveReadinessReport(),
    val checkedAtMillis: Long = System.currentTimeMillis()
)

data class BrokerDryRunReport(
    val connectorName: String = "Local Simulation Engine",
    val connected: Boolean = false,
    val dryRunPassed: Boolean = false,
    val liveAuthorized: Boolean = false,
    val simulationLocked: Boolean = true,
    val latencyMs: Double = 0.0,
    val marketPrice: Double = 0.0,
    val balance: Double = 0.0,
    val capabilities: List<String> = emptyList(),
    val statusDetail: String = "",
    val checkedAtMillis: Long = System.currentTimeMillis()
)

data class IQAirReport(
    val success: Boolean = true,
    val city: String = "London",
    val state: String = "London",
    val country: String = "United Kingdom",
    val aqiUs: Int = 42,
    val mainPollution: String = "p2",
    val temperatureC: Double = 20.0,
    val humidityPct: Int = 55,
    val windSpeedMs: Double = 3.2,
    val pressureHpa: Double = 1013.0,
    val macroImpactScore: Double = 0.95,
    val source: String = "iqair_api_v2",
    val detail: String = ""
)

enum class PracticeConnectionMode(val label: String, val subtitle: String) {
    IQ_OPTION_DIRECT(
        label = "IQ Option จริง (บนมือถือ)",
        subtitle = "เชื่อมต่อบัญชี Practice ของ IQ Option จริงตรงจากมือถือ ใช้ยอด Practice จริงในการทดสอบเทรด"
    ),
    STANDALONE_ON_DEVICE(
        label = "Standalone Sim",
        subtitle = "จำลองในเครื่อง 100% (Room SQLite + On-Device ML ไม่ต้องต่อเน็ต)"
    ),
    HYBRID_BACKEND(
        label = "Hybrid FastAPI",
        subtitle = "เชื่อมต่อผ่าน Python FastAPI + IQ Option Practice Broker"
    );

    companion object {
        fun safeValueOf(raw: String?): PracticeConnectionMode =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: IQ_OPTION_DIRECT
    }
}

data class PracticeSessionState(
    val isAuthenticated: Boolean = false,
    val email: String = "",
    val emailMasked: String = "",
    val displayName: String = "Practice Trader",
    val accountType: String = "PRACTICE",
    val connectionMode: PracticeConnectionMode = PracticeConnectionMode.IQ_OPTION_DIRECT,
    val connected: Boolean = false,
    val connectorName: String = "IQ Option Practice (Real)",
    val practiceBalance: Double = 10000.0,
    val practiceBalanceId: Long? = null,
    val currency: String = "USD",
    val marketPrice: Double = 0.0,
    val latencyMs: Double = 0.0,
    val rememberSession: Boolean = true,
    val statusDetail: String = "กรุณาลงชื่อเข้าใช้บัญชี IQ Option Practice เพื่อเริ่มทดสอบการเทรด",
    val sessionId: String = "",
    val hasSavedCredentials: Boolean = false,
    val requiresTwoFactor: Boolean = false,
    val twoFactorToken: String = "",
    val twoFactorMethod: String = "",
    val isRealBrokerSession: Boolean = false
)

enum class MlModelOrigin(val label: String) {
    ON_DEVICE("On-Device ML"),
    FASTAPI_BACKEND("FastAPI ML")
}

data class SelectableMlModel(
    val modelId: String,
    val displayName: String,
    val algorithm: String,
    val origin: MlModelOrigin,
    val accuracy: Double,
    val brierScore: Double,
    val isSelected: Boolean = false,
    val isActiveOnBackend: Boolean = false,
    val statusLabel: String = "READY",
    val description: String = ""
)

enum class TerminalCommandCategory(val label: String) {
    SYSTEM("System"),
    MARKET("Market & AI"),
    TRADING("Trading"),
    STRATEGY("Strategy & ML"),
    RISK("Risk Guard"),
    ACCOUNT("Account & Journal")
}

enum class TerminalCommandStatus {
    INFO,
    SUCCESS,
    WARNING,
    ERROR
}

data class TerminalCommandSpec(
    val command: String,
    val aliases: List<String> = emptyList(),
    val syntax: String,
    val description: String,
    val category: TerminalCommandCategory
)

data class TerminalCommandLogEntry(
    val id: String,
    val timestampMillis: Long,
    val commandText: String,
    val status: TerminalCommandStatus,
    val lines: List<String>
)
