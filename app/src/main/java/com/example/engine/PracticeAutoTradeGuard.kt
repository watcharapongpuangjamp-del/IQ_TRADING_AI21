package com.example.engine

import com.example.model.AlignmentState
import com.example.model.AutoTradeGuardState
import com.example.model.AutoTradeGuardStatus
import com.example.model.DailyPnLSummary
import com.example.model.DataQualitySummary
import com.example.model.ExecutionMode
import com.example.model.MarketRegime
import com.example.model.MultiTimeframeReport
import com.example.model.RiskPolicy
import com.example.model.SignalAnalysis
import com.example.model.StrategyConfig
import com.example.model.StrategyHealthStatus
import com.example.model.StrategyModuleSummary
import com.example.model.TradeDirection
import kotlin.math.max
import kotlin.math.roundToLong

data class AutoTradeGuardDecision(
    val shouldExecute: Boolean,
    val guardState: AutoTradeGuardState
)

/**
 * Risk-Bounded Practice Auto-Trade Guard.
 * Enforces strict SIMULATION-only execution, data integrity, probability floors,
 * concurrent exposure limits, inter-order spacing, and defensive stake scaling.
 */
object PracticeAutoTradeGuard {

    const val DEFAULT_MIN_PROBABILITY_FLOOR = 0.56
    const val DEFAULT_MAX_CONCURRENT_AUTO_TRADES = 1
    const val DEFAULT_ORDER_SPACING_MS = 45_000L

    fun evaluate(
        isAuthenticated: Boolean,
        executionMode: ExecutionMode,
        riskPolicy: RiskPolicy,
        todaySummary: DailyPnLSummary?,
        openExposure: Double,
        activeOpenTradesCount: Int,
        unresolvedOrdersCount: Int,
        replayActive: Boolean,
        isOrderInFlight: Boolean,
        dataQuality: DataQualitySummary?,
        strategy: StrategyConfig,
        selectedModule: StrategyModuleSummary?,
        signal: SignalAnalysis?,
        mtfReport: MultiTimeframeReport?,
        lastLossTimestampMillis: Long?,
        lastAutoOrderAtMillis: Long,
        todayAutoTradesCount: Int = 0,
        nowMillis: Long = System.currentTimeMillis(),
        minProbabilityFloor: Double = DEFAULT_MIN_PROBABILITY_FLOOR,
        maxConcurrentAutoTrades: Int = DEFAULT_MAX_CONCURRENT_AUTO_TRADES,
        minOrderSpacingMillis: Long = DEFAULT_ORDER_SPACING_MS,
        observedPeakDrawdown: Double = 0.0
    ): AutoTradeGuardDecision {
        val strategyName = selectedModule?.name ?: strategy.name
        val baseStake = strategy.tradeAmount.coerceIn(1.0, riskPolicy.maxTradeAmount.coerceAtLeast(1.0))
        val dailyLossUsed = max(0.0, -(todaySummary?.netPnl ?: 0.0))
        val drawdownUsed = max(todaySummary?.peakDrawdown ?: 0.0, observedPeakDrawdown)

        // Defensive stake scaling when volatility spikes or consecutive losses occurred
        val consecutiveLosses = todaySummary?.consecutiveLosses ?: 0
        val defensiveScale = when {
            signal?.regime == MarketRegime.HIGH_VOLATILITY -> 0.5
            consecutiveLosses > 0 -> 0.5
            selectedModule?.healthStatus == StrategyHealthStatus.DEGRADED -> 0.5
            else -> 1.0
        }
        val recommendedStake = max(
            1.0,
            ((baseStake * defensiveScale) * 100.0).roundToLong() / 100.0
        ).coerceAtMost(riskPolicy.maxTradeAmount.coerceAtLeast(1.0))

        fun buildDecision(
            execute: Boolean,
            status: AutoTradeGuardStatus,
            reason: String,
            cooldownRemainSec: Long = 0L
        ): AutoTradeGuardDecision = AutoTradeGuardDecision(
            shouldExecute = execute,
            guardState = AutoTradeGuardState(
                status = status,
                reason = reason,
                activeStrategyName = strategyName,
                practiceLocked = executionMode == ExecutionMode.SIMULATION,
                minProbabilityFloor = minProbabilityFloor,
                maxConcurrentAutoTrades = maxConcurrentAutoTrades,
                recommendedStake = recommendedStake,
                cooldownRemainingSec = cooldownRemainSec,
                todayAutoTradesCount = todayAutoTradesCount,
                lastAutoOrderAtMillis = lastAutoOrderAtMillis,
                dailyLossUsed = dailyLossUsed,
                drawdownUsed = drawdownUsed
            )
        )

        if (!isAuthenticated) {
            return buildDecision(false, AutoTradeGuardStatus.DISARMED, "ยังไม่ได้เข้าสู่ระบบบัญชี Practice")
        }

        if (executionMode != ExecutionMode.SIMULATION) {
            return buildDecision(
                false,
                AutoTradeGuardStatus.RISK_BLOCKED,
                "Auto-Trade ล็อกไว้เฉพาะโหมด Practice / SIMULATION เท่านั้น"
            )
        }

        if (!riskPolicy.autoTradeEnabled) {
            return buildDecision(false, AutoTradeGuardStatus.DISARMED, "Auto-Trade (Practice) ปิดอยู่")
        }

        if (riskPolicy.emergencyStopped) {
            return buildDecision(false, AutoTradeGuardStatus.RISK_BLOCKED, "Emergency Stop กำลังทำงาน — ระงับ Auto-Trade")
        }

        if (dailyLossUsed >= riskPolicy.maxDailyLoss) {
            return buildDecision(
                false,
                AutoTradeGuardStatus.RISK_BLOCKED,
                "ถึงจุดตัดขาดทุนรายวันสูงสุดแล้ว ($${String.format("%.2f", dailyLossUsed)} / $${String.format("%.2f", riskPolicy.maxDailyLoss)})"
            )
        }

        if (riskPolicy.maxDrawdown > 0.0 && drawdownUsed >= riskPolicy.maxDrawdown) {
            return buildDecision(
                false,
                AutoTradeGuardStatus.RISK_BLOCKED,
                "ถึงเพดาน Max Drawdown แล้ว ($${String.format("%.2f", drawdownUsed)} / $${String.format("%.2f", riskPolicy.maxDrawdown)})"
            )
        }

        if (replayActive) {
            return buildDecision(false, AutoTradeGuardStatus.WAIT_SIGNAL, "หยุด Auto-Trade ชั่วคราวระหว่างโหมด Replay")
        }

        if (unresolvedOrdersCount > 0) {
            return buildDecision(
                false,
                AutoTradeGuardStatus.COOLDOWN,
                "มีคำสั่งสถานะ PENDING/UNKNOWN ค้างตรวจสอบ $unresolvedOrdersCount รายการ"
            )
        }

        if (isOrderInFlight) {
            return buildDecision(false, AutoTradeGuardStatus.COOLDOWN, "กำลังดำเนินการส่งคำสั่งบน Practice...")
        }

        if (activeOpenTradesCount >= maxConcurrentAutoTrades) {
            return buildDecision(
                false,
                AutoTradeGuardStatus.COOLDOWN,
                "เปิดคำสั่งค้างไว้แล้ว $activeOpenTradesCount/$maxConcurrentAutoTrades ไม้ — รอผลปิดรอบก่อนหน้า"
            )
        }

        if (dataQuality != null && !dataQuality.valid) {
            return buildDecision(
                false,
                AutoTradeGuardStatus.WAIT_SIGNAL,
                "คุณภาพข้อมูลยังไม่ผ่านเกณฑ์: ${dataQuality.reason}"
            )
        }

        val elapsedSinceAuto = nowMillis - lastAutoOrderAtMillis
        if (lastAutoOrderAtMillis > 0L && elapsedSinceAuto in 0 until minOrderSpacingMillis) {
            val remainSec = ((minOrderSpacingMillis - elapsedSinceAuto) / 1000L).coerceAtLeast(1L)
            return buildDecision(
                false,
                AutoTradeGuardStatus.COOLDOWN,
                "พักจังหวะ Auto-Trade อีก ${remainSec} วินาทีเพื่อกันสั่งซ้ำ",
                cooldownRemainSec = remainSec
            )
        }

        if (signal == null || signal.direction == TradeDirection.NO_TRADE) {
            return buildDecision(
                false,
                AutoTradeGuardStatus.WAIT_SIGNAL,
                signal?.explanation ?: "สัญญาณ AI ยังเป็น NO TRADE — รอจังหวะที่ชัดเจน"
            )
        }

        if (signal.calibratedProbability < minProbabilityFloor) {
            return buildDecision(
                false,
                AutoTradeGuardStatus.WAIT_SIGNAL,
                "Calibrated Prob ${(signal.calibratedProbability * 100).toInt()}% ต่ำกว่าเกณฑ์ขั้นต่ำ ${(minProbabilityFloor * 100).toInt()}%"
            )
        }

        val minConf = max(strategy.minConfidence, selectedModule?.defaultConfig?.minConfidence ?: strategy.minConfidence)
        if (signal.confidenceScore < minConf) {
            return buildDecision(
                false,
                AutoTradeGuardStatus.WAIT_SIGNAL,
                "Confidence ${signal.confidenceScore}% ต่ำกว่าเกณฑ์กลยุทธ์ $minConf%"
            )
        }

        if (mtfReport?.alignmentState == AlignmentState.CONFLICTING && selectedModule?.strategyId == "mtf_confirmation") {
            return buildDecision(
                false,
                AutoTradeGuardStatus.WAIT_SIGNAL,
                "ข้ามรอบอัตโนมัติ: สัญญาณข้ามกรอบเวลา (MTF) ยังขัดแย้ง"
            )
        }

        val riskCheck = RiskManagementEngine.validateOrder(
            policy = riskPolicy,
            todaySummary = todaySummary,
            openExposure = openExposure,
            requestedAmount = recommendedStake,
            direction = signal.direction,
            mode = executionMode,
            backendReadyForLive = false,
            lastLossTimestampMillis = lastLossTimestampMillis,
            nowMillis = nowMillis,
            observedPeakDrawdown = drawdownUsed
        )

        if (!riskCheck.allowed) {
            return buildDecision(false, AutoTradeGuardStatus.RISK_BLOCKED, riskCheck.reason)
        }

        val scaleTag = if (defensiveScale < 1.0) " (ลดขนาดไม้ป้องกันความเสี่ยงเหลือ $$recommendedStake)" else ""
        return buildDecision(
            true,
            AutoTradeGuardStatus.ARMED,
            "พร้อมยิง Practice ${signal.direction.name} • $strategyName (P=${(signal.calibratedProbability * 100).toInt()}%)$scaleTag"
        )
    }
}
