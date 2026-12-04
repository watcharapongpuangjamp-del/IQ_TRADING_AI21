package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.QueryStats
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.model.MarketRegime
import com.example.model.PerformanceAnalyticsReport
import com.example.model.PerformanceBreakdownRow
import com.example.model.TradeStatus
import com.example.ui.theme.LocalTradingColors
import kotlin.math.abs

@Composable
fun TerminalAutoTradeTelemetryCard(
    report: PerformanceAnalyticsReport,
    currentRegime: MarketRegime?,
    onOpenAutoTradeAnalytics: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tradingColors = LocalTradingColors.current
    val autoSummary = report.autoTradeSummary
    val activeRegime = currentRegime ?: MarketRegime.UNKNOWN
    val activeRegimeStats = report.autoByRegime.firstOrNull {
        it.label.equals(activeRegime.name, ignoreCase = true)
    }

    Surface(
        color = tradingColors.surfaceElevated,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, tradingColors.cyan.copy(alpha = 0.45f)),
        modifier = modifier
            .fillMaxWidth()
            .testTag("terminal_auto_trade_telemetry_card")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.QueryStats,
                        contentDescription = "Auto-Trade Telemetry",
                        tint = tradingColors.cyan
                    )
                    Column {
                        Text(
                            text = "Auto-Trade Regime Telemetry",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "สถิติ Auto-Trade แยกตามสภาวะตลาด (SIM/Practice)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Surface(
                    color = tradingColors.cyanContainer,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, tradingColors.cyan.copy(alpha = 0.45f))
                ) {
                    Text(
                        text = "PRACTICE AUTO",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = tradingColors.cyan,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            // 4 KPI Summary Cells
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TelemetryKpiCell(
                    label = "Auto Trades",
                    value = "${autoSummary.totalTrades} (${autoSummary.wins}W/${autoSummary.losses}L)",
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                TelemetryKpiCell(
                    label = "Auto Win Rate",
                    value = String.format("%.1f%%", autoSummary.winRatePct),
                    color = if (autoSummary.winRatePct >= 55.0) tradingColors.bullish else tradingColors.cyan,
                    modifier = Modifier.weight(1f)
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val pnlPositive = autoSummary.netPnl >= 0.0
                TelemetryKpiCell(
                    label = "Auto Net P&L",
                    value = "${if (pnlPositive) "+" else "-"}$${String.format("%.2f", abs(autoSummary.netPnl))}",
                    color = if (pnlPositive) tradingColors.bullish else tradingColors.bearish,
                    modifier = Modifier.weight(1f)
                )
                TelemetryKpiCell(
                    label = "Auto Profit Factor",
                    value = String.format("%.2f", autoSummary.profitFactor),
                    color = if (autoSummary.profitFactor >= 1.2) tradingColors.bullish else tradingColors.warning,
                    modifier = Modifier.weight(1f)
                )
            }

            // Active Market Regime Spotlight
            Surface(
                color = tradingColors.surfaceCanvas,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, tradingColors.cardBorder),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("terminal_active_regime_spotlight")
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Regime ปัจจุบัน: ${activeRegime.labelTh} (${activeRegime.name})",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = tradingColors.cyan
                        )
                        if (activeRegimeStats != null) {
                            val rPos = activeRegimeStats.netPnl >= 0.0
                            Text(
                                text = "${if (rPos) "+" else "-"}$${String.format("%.2f", abs(activeRegimeStats.netPnl))}",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = if (rPos) tradingColors.bullish else tradingColors.bearish
                            )
                        }
                    }
                    if (activeRegimeStats != null) {
                        Text(
                            text = "Auto ในสภาวะนี้: ${activeRegimeStats.totalTrades} ไม้ • Win ${String.format("%.1f%%", activeRegimeStats.winRatePct)} • PF ${String.format("%.2f", activeRegimeStats.profitFactor)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    } else {
                        Text(
                            text = "ยังไม่มีประวัติ Auto-Trade ใน Regime นี้ — ระบบจะบันทึกอัตโนมัติเมื่อเปิด/ปิดไม้",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Horizontal Regime Strip
            if (report.autoByRegime.isNotEmpty()) {
                Text(
                    text = "ผล Auto-Trade แยกตาม Regime",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    report.autoByRegime.forEach { row ->
                        val isBest = report.bestAutoRegime?.label == row.label && row.netPnl > 0.0
                        val isWorst = report.worstAutoRegime?.label == row.label && row.netPnl < 0.0
                        TerminalRegimeChipCard(
                            row = row,
                            tagBadge = when {
                                isBest -> "BEST"
                                isWorst -> "WEAK"
                                else -> null
                            }
                        )
                    }
                }
            }

            // Recent Settled Auto-Trades
            if (report.recentAutoTrades.isNotEmpty()) {
                HorizontalDivider(color = tradingColors.cardBorder)
                Text(
                    text = "บันทึกล่าสุด (Practice Auto-Trade)",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    report.recentAutoTrades.take(3).forEach { trade ->
                        val won = TradeStatus.safeValueOf(trade.status) == TradeStatus.WON
                        val pnlColor = if (won) tradingColors.bullish else tradingColors.bearish
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "[AUTO] ${trade.instrument} ${trade.direction} • ${trade.marketRegime}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "${if (trade.pnl >= 0) "+" else "-"}$${String.format("%.2f", abs(trade.pnl))}",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = pnlColor
                            )
                        }
                    }
                }
            }

            OutlinedButton(
                onClick = onOpenAutoTradeAnalytics,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, tradingColors.cyan.copy(alpha = 0.6f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("view_auto_pnl_analytics_button")
            ) {
                Text(
                    text = "วิเคราะห์ Auto-Trade & Regime ใน P&L",
                    style = MaterialTheme.typography.labelLarge,
                    color = tradingColors.cyan,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.width(6.dp))
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                    contentDescription = "ไปยังหน้า P&L",
                    tint = tradingColors.cyan,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun TerminalRegimeChipCard(
    row: PerformanceBreakdownRow,
    tagBadge: String?
) {
    val tradingColors = LocalTradingColors.current
    val pnlPositive = row.netPnl >= 0.0
    val accent = when (tagBadge) {
        "BEST" -> tradingColors.bullish
        "WEAK" -> tradingColors.bearish
        else -> tradingColors.cyan
    }

    Surface(
        color = tradingColors.surfaceCanvas,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.45f)),
        modifier = Modifier
            .width(168.dp)
            .testTag("terminal_regime_stat_${row.label}")
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = row.label,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    modifier = Modifier.weight(1f)
                )
                if (tagBadge != null) {
                    Text(
                        text = tagBadge,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = accent
                    )
                }
            }
            Text(
                text = "Win ${String.format("%.1f%%", row.winRatePct)} (${row.wins}W/${row.losses}L)",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            LinearProgressIndicator(
                progress = { (row.winRatePct / 100.0).toFloat().coerceIn(0f, 1f) },
                color = if (pnlPositive) tradingColors.bullish else tradingColors.bearish,
                trackColor = tradingColors.cardBorder,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .clip(RoundedCornerShape(4.dp))
            )
            Text(
                text = "${if (pnlPositive) "+" else "-"}$${String.format("%.2f", abs(row.netPnl))} • PF ${String.format("%.2f", row.profitFactor)}",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = if (pnlPositive) tradingColors.bullish else tradingColors.bearish
            )
        }
    }
}

@Composable
private fun TelemetryKpiCell(
    label: String,
    value: String,
    color: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier
) {
    val tradingColors = LocalTradingColors.current
    Surface(
        color = tradingColors.surfaceCanvas,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, tradingColors.cardBorder),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
            Text(
                text = value,
                style = MaterialTheme.typography.labelMedium,
                color = color,
                fontWeight = FontWeight.Bold,
                maxLines = 1
            )
        }
    }
}
