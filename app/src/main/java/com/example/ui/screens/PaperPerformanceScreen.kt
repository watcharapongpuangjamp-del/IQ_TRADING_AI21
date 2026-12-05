package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.remote.PaperPerformanceDashboardDto
import com.example.data.remote.PaperPerformanceMetricsDto
import com.example.data.remote.PaperTradeDto
import com.example.viewmodel.LocalUiState
import java.util.Locale

@Composable
fun PaperPerformanceScreen(
    state: LocalUiState<PaperPerformanceDashboardDto>,
    isBusy: Boolean,
    onRefresh: () -> Unit
) {
    LaunchedEffect(Unit) { onRefresh() }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("AI Paper Performance", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                        Text("ผลการจำลองแยกจาก P&L และคำสั่งซื้อขายจริง", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    OutlinedButton(onClick = onRefresh, enabled = !isBusy) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh")
                        Text("Refresh")
                    }
                }
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        "PAPER / SIMULATED  •  ไม่ใช่ข้อมูลจาก Broker",
                        modifier = Modifier.padding(12.dp),
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }
        }

        when (state) {
            is LocalUiState.Loading -> item {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CircularProgressIndicator()
                    Text("กำลังโหลด Paper Ledger...")
                }
            }
            is LocalUiState.Error -> item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("โหลดข้อมูลไม่สำเร็จ", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)
                        Text(state.message, style = MaterialTheme.typography.bodyMedium)
                        Button(onClick = onRefresh, enabled = !isBusy) { Text("ลองอีกครั้ง") }
                    }
                }
            }
            is LocalUiState.Success -> {
                val report = state.data
                item { SummaryCard(report.summary) }
                item {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text("แหล่งข้อมูล", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(
                                report.source.ifBlank { "UNKNOWN_SOURCE" },
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                if (report.generated_at.isBlank()) "เวลา Snapshot: ไม่ระบุ" else "เวลา Snapshot (UTC): ${report.generated_at}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                val groupLabels = mapOf(
                    "model_id" to "Model Performance",
                    "strategy_id" to "Strategy Performance",
                    "asset_id" to "Asset Performance",
                    "timeframe_seconds" to "Timeframe Performance",
                    "provider" to "Provider Performance"
                )
                groupLabels.forEach { (key, label) ->
                    val rows = report.breakdowns[key].orEmpty()
                    if (rows.isNotEmpty()) {
                        item { Text(label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold) }
                        items(rows.entries.toList(), key = { "${key}_${it.key}" }) { entry ->
                            BreakdownRow(entry.key, entry.value)
                        }
                    }
                }

                item {
                    Text("Recent Paper Trades", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                }
                if (report.recent_trades.isEmpty()) {
                    item {
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                "ยังไม่มี Paper Trade ใน Ledger แยกนี้ ข้อมูลจะปรากฏเมื่อมีรายการจำลองถูกบันทึก",
                                modifier = Modifier.padding(16.dp),
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                } else {
                    items(report.recent_trades, key = { it.trade_id }) { trade -> PaperTradeRow(trade) }
                }

                if (report.limitations.isNotEmpty()) {
                    item {
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("ข้อจำกัดของข้อมูล", fontWeight = FontWeight.Bold)
                                report.limitations.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                            }
                        }
                    }
                }
            }
        }
        item { Spacer(Modifier.height(8.dp)) }
    }
}

@Composable
private fun SummaryCard(metrics: PaperPerformanceMetricsDto) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Overall Paper Results", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MetricCell("Trades", metrics.trades.toString(), Modifier.weight(1f))
                MetricCell("Settled", metrics.settled.toString(), Modifier.weight(1f))
                MetricCell("Open", metrics.open_trades.toString(), Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MetricCell("Win Rate", percent(metrics.win_rate), Modifier.weight(1f))
                MetricCell("Net P&L", money(metrics.net_pnl), Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MetricCell("Profit Factor", if (metrics.profit_factor_unbounded) "∞" else metrics.profit_factor?.let { number(it) } ?: "N/A", Modifier.weight(1f))
                MetricCell("Expectancy", money(metrics.expectancy_per_settled_trade), Modifier.weight(1f))
                MetricCell("Max DD", money(metrics.max_drawdown), Modifier.weight(1f))
            }
            Text("W ${metrics.wins}  •  L ${metrics.losses}  •  D ${metrics.draws}", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun MetricCell(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun BreakdownRow(label: String, metrics: PaperPerformanceMetricsDto) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(label.ifBlank { "UNASSIGNED" }, fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("${metrics.trades} trades", style = MaterialTheme.typography.bodySmall)
                Text("Win ${percent(metrics.win_rate)}", style = MaterialTheme.typography.bodySmall)
                Text("P&L ${money(metrics.net_pnl)}", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun PaperTradeRow(trade: PaperTradeDto) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Text("${trade.asset_id} • ${trade.direction}", fontWeight = FontWeight.Bold)
                Text(trade.outcome ?: trade.status, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
            }
            Text(
                "${trade.provider} • ${timeframeLabel(trade.timeframe_seconds)} • Model: ${trade.model_id ?: "UNASSIGNED"}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                "Strategy: ${trade.strategy_id ?: "UNASSIGNED"} • Stake: ${money(trade.stake)} • P&L: ${trade.pnl?.let { money(it) } ?: "Pending"}",
                style = MaterialTheme.typography.bodySmall
            )
            Text("เปิด: ${trade.opened_at}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun number(value: Double): String = String.format(Locale.US, "%.2f", value)
private fun percent(value: Double): String = String.format(Locale.US, "%.1f%%", value * 100.0)
private fun money(value: String): String = value.toDoubleOrNull()?.let { String.format(Locale.US, "%.2f", it) } ?: value
private fun timeframeLabel(seconds: Int): String = when (seconds) {
    60 -> "1m"
    300 -> "5m"
    900 -> "15m"
    else -> "${seconds}s"
}
