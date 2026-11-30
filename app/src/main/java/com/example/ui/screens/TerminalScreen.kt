package com.example.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AutoGraph
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.PauseCircle
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.engine.LocalMlModelEngine
import com.example.model.DriftStatus
import com.example.model.ExecutionMode
import com.example.model.ExecutionStage
import com.example.model.MlModelOrigin
import com.example.model.RiskPolicy
import com.example.model.SUPPORTED_INSTRUMENTS
import com.example.model.SelectableMlModel
import com.example.model.StrategyConfig
import com.example.model.StreamTransportMode
import com.example.model.Timeframe
import com.example.model.TradingInvestmentMode
import com.example.model.TradeDirection
import com.example.model.UserProfile
import com.example.ui.components.CandlestickChartPanel
import com.example.ui.components.MultiTimeframeIntelligenceCard
import com.example.ui.components.SimulatorReplayBarCard
import com.example.ui.theme.LocalTradingColors
import com.example.viewmodel.TerminalLogLevel
import com.example.viewmodel.TerminalUiState

@Composable
fun TerminalScreen(
    terminalState: TerminalUiState,
    userProfile: UserProfile?,
    activeStrategy: StrategyConfig,
    riskPolicy: RiskPolicy,
    backendConnected: Boolean,
    onSelectInstrument: (String) -> Unit,
    onSelectTimeframe: (Timeframe) -> Unit,
    onSelectTradingInvestmentMode: (TradingInvestmentMode) -> Unit = {},
    onToggleAutoTrade: (Boolean) -> Unit,
    onManualTrade: (TradeDirection?) -> Unit,
    onEmergencyStop: () -> Unit,
    onResetEmergencyStop: () -> Unit,
    onStartReplay: () -> Unit,
    onStepReplay: (Int) -> Unit,
    onResetReplay: () -> Unit,
    onExitReplay: () -> Unit,
    onReconcileOrders: () -> Unit = {},
    selectableMlModels: List<SelectableMlModel> = LocalMlModelEngine.BUILTIN_MODELS,
    selectedMlModelId: String = LocalMlModelEngine.MODEL_XGB_ENSEMBLE,
    onSelectMlModel: (String) -> Unit = {},
    modifier: Modifier = Modifier,
    backendConnectorName: String = "",
    backendCapabilities: List<String> = emptyList(),
    onRefreshCripsyMarketData: () -> Unit = {},
    onSetTerminalLogLevel: (TerminalLogLevel) -> Unit = {},
    onClearTerminalLogs: () -> Unit = {}
) {
    val tradingColors = LocalTradingColors.current
    val isCripsyConnector = backendConnected && backendConnectorName.contains("cripsy", ignoreCase = true)
    val hasOrderCapability = backendCapabilities.any {
        it in setOf("DEMO_ORDERS", "PAPER_ORDERS", "LIVE_ORDERS")
    }
    val isCripsyReadOnly = isCripsyConnector && !hasOrderCapability
    val mode = ExecutionMode.safeValueOf(userProfile?.executionMode)
    val balance = userProfile?.simulationBalance ?: 10000.0
    val instrumentSpec = SUPPORTED_INSTRUMENTS.firstOrNull { it.symbol == terminalState.selectedInstrument }
        ?: SUPPORTED_INSTRUMENTS.first()
    val activeSelectedMlModel = selectableMlModels.firstOrNull { it.modelId == selectedMlModelId || it.isSelected }
        ?: LocalMlModelEngine.BUILTIN_MODELS.first()

    var showAutoTradeWarningDialog by remember { mutableStateOf(false) }

    if (showAutoTradeWarningDialog) {
        AlertDialog(
            onDismissRequest = { showAutoTradeWarningDialog = false },
            title = { Text("ยืนยันเปิดใช้งาน Auto-Trading (SIMULATION)") },
            text = { Text("ระบบจะทำการเทรดอัตโนมัติเฉพาะในบัญชี Practice (SIMULATION) เท่านั้น โดยอิงตามสัญญาณ ML และผ่านการตรวจสอบ Risk Guard อย่างเคร่งครัด ต้องการเปิดใช้งานหรือไม่?") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showAutoTradeWarningDialog = false
                        onToggleAutoTrade(true)
                    },
                    modifier = Modifier.testTag("confirm_auto_trade_button")
                ) {
                    Text("ยืนยันเปิดใช้งาน", color = tradingColors.bullish, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showAutoTradeWarningDialog = false },
                    modifier = Modifier.testTag("dismiss_auto_trade_button")
                ) {
                    Text("ยกเลิก", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            containerColor = tradingColors.surfaceElevated,
            textContentColor = MaterialTheme.colorScheme.onSurface,
            titleContentColor = MaterialTheme.colorScheme.onSurface
        )
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Top Terminal Status & Emergency Kill Switch
        item {
            Surface(
                color = tradingColors.surfaceElevated,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, tradingColors.cardBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val isLiveBrokerTransport = terminalState.streamTransport == StreamTransportMode.IQ_OPTION_WS &&
                                terminalState.wsState.marketConnected
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (riskPolicy.emergencyStopped) tradingColors.bearish
                                        else if (backendConnected || isLiveBrokerTransport) tradingColors.bullish
                                        else tradingColors.cyan
                                    )
                            )
                            Text(
                                text = "${mode.label} • ${terminalState.streamTransport.label}",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (mode == ExecutionMode.LIVE) tradingColors.warning else tradingColors.cyan
                            )
                        }
                        val ws = terminalState.wsState
                        val isIqWs = terminalState.streamTransport == StreamTransportMode.IQ_OPTION_WS && ws.marketConnected
                        val activeWsChannels = listOf(ws.marketConnected, ws.signalConnected, ws.systemConnected).count { it }
                        val wsStatusLabel = when {
                            isIqWs -> "IQ Option Live WS • Practice Connected"
                            activeWsChannels > 0 -> "WS Channels $activeWsChannels/3 (Market•Signal•Sys)"
                            ws.isFallbackPolling -> "Fallback Polling (Retry #${ws.reconnectAttempt})"
                            backendConnected -> "REST Connected"
                            else -> "Local Sim Stream"
                        }
                        Text(
                            text = wsStatusLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (activeWsChannels > 0 || isIqWs) tradingColors.bullish else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("ws_channel_status_label")
                        )
                        Text(
                            text = "$${String.format("%,.2f", balance)}",
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }

                    if (riskPolicy.emergencyStopped) {
                        Button(
                            onClick = onResetEmergencyStop,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = tradingColors.warning,
                                contentColor = tradingColors.surfaceCanvas
                            ),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.testTag("reset_emergency_stop_button")
                        ) {
                            Text("ปลดล็อก Stop", fontWeight = FontWeight.Bold)
                        }
                    } else {
                        Button(
                            onClick = onEmergencyStop,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = tradingColors.bearish,
                                contentColor = MaterialTheme.colorScheme.onError
                            ),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.testTag("emergency_stop_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Warning,
                                contentDescription = "Emergency Stop",
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("KILL STOP", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        // Cripsy Practice exposes broker market data and guarded manual orders.
        if (isCripsyConnector) {
            item {
                Surface(
                    color = tradingColors.warningContainer,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, tradingColors.warning.copy(alpha = 0.65f)),
                    modifier = Modifier.fillMaxWidth().testTag("cripsy_read_only_capability_banner")
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "CRIPSY API • PRACTICE MANUAL ORDERS",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = tradingColors.warning
                        )
                        Text(
                            text = "เชื่อมต่อบัญชี Practice และส่งคำสั่ง CALL / PUT แบบ Manual ผ่าน Cripsy Native API ได้ โดยตรวจสอบสถานะบัญชีก่อนส่งทุกครั้ง",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "เปิดเฉพาะ Manual Trade • Auto Trade, Digital และ Future ยังปิดไว้ใน Phase C1",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = tradingColors.warning
                        )
                    }
                }
            }
        }

        // Cripsy Phase B4/C1: native Broker catalog and Practice market snapshot.
        if (isCripsyConnector) {
            item {
                Surface(
                    color = tradingColors.surfaceElevated,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, tradingColors.cyan.copy(alpha = 0.55f)),
                    modifier = Modifier.fillMaxWidth().testTag("cripsy_market_terminal")
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text("BROKER MARKET DATA • PRACTICE", fontWeight = FontWeight.Bold, color = tradingColors.cyan)
                                Text("ข้อมูลอ่านจาก Cripsy Native API เท่านั้น", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            TextButton(onClick = onRefreshCripsyMarketData, enabled = !terminalState.cripsyMarketLoading) {
                                Text(if (terminalState.cripsyMarketLoading) "กำลังโหลด..." else "Refresh")
                            }
                        }
                        if (terminalState.cripsyAssets.isNotEmpty()) {
                            Text("Asset Catalog (${terminalState.cripsyAssets.size})", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                            Row(
                                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                terminalState.cripsyAssets.take(60).forEach { asset ->
                                    FilterChip(
                                        selected = asset.symbol == terminalState.selectedInstrument,
                                        enabled = asset.status.equals("Open", ignoreCase = true),
                                        onClick = {
                                            onSelectInstrument(asset.symbol)
                                        },
                                        label = { Text("${asset.symbol} • ${asset.status}") },
                                        modifier = Modifier.testTag("cripsy_asset_${asset.symbol}")
                                    )
                                }
                            }
                        } else {
                            Text("ยังไม่ได้รับ Asset Catalog จาก Broker", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        val status = terminalState.cripsyAssetStatus?.status ?: "ยังไม่ตรวจสอบ"
                        val payout = terminalState.cripsyPayout?.let { "${String.format("%.1f", it.profit_percent)}% • ${it.expiration_seconds}s" } ?: "ไม่พร้อมใช้งาน"
                        val latestTick = terminalState.cripsyTicks.lastOrNull()
                        Text("Asset: ${terminalState.selectedInstrument}  |  Market: $status", style = MaterialTheme.typography.bodySmall)
                        Text("Payout: $payout", style = MaterialTheme.typography.bodySmall)
                        Text(
                            text = latestTick?.let { "Tick: ${it.price}  Bid: ${it.bid ?: "—"}  Ask: ${it.ask ?: "—"}" } ?: "Tick: ไม่มี Tick ในช่วงเวลาที่ร้องขอ",
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
                        )
                        terminalState.cripsyMarketError?.let {
                            Text(it, style = MaterialTheme.typography.labelSmall, color = tradingColors.warning)
                        }
                        terminalState.cripsyMarketUpdatedAtMillis?.let {
                            Text("Updated: ${java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date(it))}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text("READ-ONLY • ไม่ส่งคำสั่งซื้อขาย • ไม่ใช้ข้อมูลจำลอง", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = tradingColors.warning)
                    }
                }
            }
        }

        // 1a. Unresolved Order Reconciliation Guard Banner
        if (terminalState.unresolvedOrdersCount > 0) {
            item {
                Surface(
                    color = tradingColors.warningContainer,
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, tradingColors.warning.copy(alpha = 0.7f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "พบออเดอร์ค้าง ${terminalState.unresolvedOrdersCount} รายการ (PENDING / UNKNOWN)",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = tradingColors.warning
                            )
                            Text(
                                text = "Risk Gate จะปิดออเดอร์ย้อนหลังผ่าน Reconciliation ก่อนเปิดไม้ใหม่ (ห้ามยิงซ้ำเมื่อ UNKNOWN)",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        Button(
                            onClick = onReconcileOrders,
                            enabled = !terminalState.isReconciling,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = tradingColors.warning,
                                contentColor = tradingColors.surfaceCanvas
                            ),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("reconcile_orders_button")
                        ) {
                            Text(
                                text = if (terminalState.isReconciling) "กำลังตรวจ..." else "Reconcile",
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }

        // 1c. ML Drift Monitoring Alert Banner (Alerts only; never auto-swaps model)
        if (terminalState.activeModelDriftStatus != DriftStatus.HEALTHY) {
            item {
                val isCritical = terminalState.activeModelDriftStatus == DriftStatus.DRIFT_DETECTED
                val alertColor = if (isCritical) tradingColors.bearish else tradingColors.warning
                val alertBg = if (isCritical) tradingColors.bearishContainer else tradingColors.warningContainer
                Surface(
                    color = alertBg,
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, alertColor.copy(alpha = 0.7f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("ml_drift_alert_banner")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Warning,
                            contentDescription = "ML Model Drift Alert",
                            tint = alertColor,
                            modifier = Modifier.size(22.dp)
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "ML Drift Monitor: ${terminalState.activeModelDriftStatus.labelTh} (Score ${String.format("%.2f", terminalState.activeModelDriftScore)})",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = alertColor
                            )
                            Text(
                                text = terminalState.activeModelDriftNotes.ifBlank {
                                    "ตรวจพบความเบี่ยงเบนของฟีเจอร์หรือ Win Rate ลดลง — กรุณาตรวจสอบและกด Rollback เองในแท็บ Strategy -> ML Models (ระบบไม่เปลี่ยนโมเดลอัตโนมัติ)"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            }
        }

        // 1.8. Trading Investment Mode Selector (Blitz, Binary, Digital, Futures)
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "โหมดการลงทุน: ${terminalState.tradingInvestmentMode.labelTh}",
                        style = MaterialTheme.typography.labelMedium,
                        color = tradingColors.cyan,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = terminalState.tradingInvestmentMode.description,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TradingInvestmentMode.entries.forEach { mode ->
                        val selected = mode == terminalState.tradingInvestmentMode
                        FilterChip(
                            selected = selected,
                            enabled = !isCripsyReadOnly,
                            onClick = { onSelectTradingInvestmentMode(mode) },
                            label = { Text(mode.labelTh, style = MaterialTheme.typography.labelSmall) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = tradingColors.warningContainer,
                                selectedLabelColor = tradingColors.warning
                            ),
                            modifier = Modifier.testTag("mode_${mode.code}")
                        )
                    }
                }
            }
        }

        // 2. Instrument & Timeframe Selector
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (isCripsyReadOnly) {
                    Text(
                        text = "เลือกสินทรัพย์จาก Native Broker Catalog ในแผงด้านบน",
                        style = MaterialTheme.typography.labelSmall,
                        color = tradingColors.warning,
                        modifier = Modifier.testTag("cripsy_fixed_instrument_label")
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SUPPORTED_INSTRUMENTS.forEach { spec ->
                        val selected = spec.symbol == terminalState.selectedInstrument
                        FilterChip(
                            selected = selected,
                            enabled = !isCripsyReadOnly,
                            onClick = { onSelectInstrument(spec.symbol) },
                            label = {
                                Text(
                                    text = if (isCripsyReadOnly) spec.symbol else "${spec.symbol} (${(spec.payoutRate * 100).toInt()}%)",
                                    style = MaterialTheme.typography.labelMedium
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = tradingColors.cyanContainer,
                                selectedLabelColor = tradingColors.cyan
                            ),
                            modifier = Modifier.testTag("instrument_${spec.symbol.replace("/", "_")}")
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Timeframe.entries.forEach { tf ->
                            FilterChip(
                                selected = tf == terminalState.selectedTimeframe,
                                onClick = { onSelectTimeframe(tf) },
                                label = { Text(tf.code, style = MaterialTheme.typography.labelMedium) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = tradingColors.bullishContainer,
                                    selectedLabelColor = tradingColors.bullish
                                ),
                                modifier = Modifier.testTag("timeframe_${tf.code}")
                            )
                        }
                    }
                    Text(
                        text = "กลยุทธ์: ${activeStrategy.name}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // 3. Interactive Candlestick + Technical Indicators Chart
        item {
            CandlestickChartPanel(
                candles = terminalState.candles,
                snapshot = terminalState.technicalSnapshot,
                decimals = instrumentSpec.decimals
            )
        }

        // 3b. Historical Simulator Replay Controls (Zero Look-Ahead)
        item {
            SimulatorReplayBarCard(
                replayState = terminalState.replayState,
                isBusy = terminalState.isReplayBusy,
                onStartReplay = onStartReplay,
                onStepReplay = onStepReplay,
                onResetReplay = onResetReplay,
                onExitReplay = onExitReplay
            )
        }

        // 3c. Multi-Timeframe Confirmation Matrix (1m Primary + 5m/15m Confirmation)
        if (terminalState.mtfReport != null) {
            item {
                MultiTimeframeIntelligenceCard(
                    mtfReport = terminalState.mtfReport,
                    dataQuality = terminalState.dataQuality
                )
            }
        }

        // 3d. Selectable ML Model Engine for Manual & Auto Practice Trades
        item {
            Surface(
                color = tradingColors.surfaceElevated,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, tradingColors.cyan.copy(alpha = 0.45f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("terminal_ml_model_selector")
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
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
                            Icon(Icons.Rounded.AutoGraph, contentDescription = null, tint = tradingColors.cyan)
                            Column {
                                Text(
                                    text = "ML Model Engine (Practice Manual & Auto)",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "${activeSelectedMlModel.displayName} • ${activeSelectedMlModel.origin.label} • Acc ${(activeSelectedMlModel.accuracy * 100).toInt()}% • Brier ${String.format("%.3f", activeSelectedMlModel.brierScore)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = tradingColors.cyan
                                )
                            }
                        }
                        Surface(
                            color = if (activeSelectedMlModel.origin == MlModelOrigin.FASTAPI_BACKEND) {
                                tradingColors.bullishContainer
                            } else {
                                tradingColors.cyanContainer
                            },
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text(
                                text = activeSelectedMlModel.statusLabel,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = if (activeSelectedMlModel.origin == MlModelOrigin.FASTAPI_BACKEND) {
                                    tradingColors.bullish
                                } else {
                                    tradingColors.cyan
                                },
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        selectableMlModels.forEach { model ->
                            val isSelected = model.modelId == selectedMlModelId || model.isSelected
                            FilterChip(
                                selected = isSelected,
                                onClick = { onSelectMlModel(model.modelId) },
                                label = {
                                    Text(
                                        text = "${model.displayName} (${(model.accuracy * 100).toInt()}%)",
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = if (model.origin == MlModelOrigin.FASTAPI_BACKEND) {
                                        tradingColors.bullishContainer
                                    } else {
                                        tradingColors.cyanContainer
                                    },
                                    selectedLabelColor = if (model.origin == MlModelOrigin.FASTAPI_BACKEND) {
                                        tradingColors.bullish
                                    } else {
                                        tradingColors.cyan
                                    }
                                ),
                                modifier = Modifier.testTag("ml_model_chip_${model.modelId}")
                            )
                        }
                    }

                    if (activeSelectedMlModel.description.isNotBlank()) {
                        Text(
                            text = activeSelectedMlModel.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        // 4. AI Signal & Evidence Breakdown Card
        item {
            val signal = terminalState.signalAnalysis
            val snapshot = terminalState.technicalSnapshot
            Surface(
                color = tradingColors.surfaceElevated,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, tradingColors.cardBorder),
                modifier = Modifier.fillMaxWidth()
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
                        Column {
                            Text(
                                text = "AI SIGNAL • ${signal?.sourceLabel ?: "Local Heuristic"}",
                                style = MaterialTheme.typography.labelSmall,
                                color = tradingColors.cyan
                            )
                            Text(
                                text = snapshot?.regime?.labelTh ?: "กำลังประเมินตลาด",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }

                        AnimatedContent(targetState = signal?.direction ?: TradeDirection.NO_TRADE, label = "dir") { dir ->
                            val (bg, fg, label) = when (dir) {
                                TradeDirection.CALL -> Triple(tradingColors.bullishContainer, tradingColors.bullish, "CALL ▲")
                                TradeDirection.PUT -> Triple(tradingColors.bearishContainer, tradingColors.bearish, "PUT ▼")
                                TradeDirection.NO_TRADE -> Triple(tradingColors.warningContainer, tradingColors.warning, "NO TRADE")
                            }
                            Surface(
                                color = bg,
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, fg.copy(alpha = 0.6f))
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = fg,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }

                    if (signal != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            MetricProgressBox(
                                title = "Model Confidence",
                                valueLabel = "${signal.confidenceScore}%",
                                progress = signal.confidenceScore / 100f,
                                barColor = tradingColors.cyan,
                                modifier = Modifier.weight(1f)
                            )
                            MetricProgressBox(
                                title = "Calibrated Win Prob.",
                                valueLabel = "${(signal.calibratedProbability * 100).toInt()}%",
                                progress = signal.calibratedProbability.toFloat(),
                                barColor = tradingColors.bullish,
                                modifier = Modifier.weight(1f)
                            )
                        }

                        if (snapshot != null) {
                            Text(
                                text = "Pattern: ${snapshot.candlestickPattern} • ATR Volatility: ${String.format("%.2f%%", snapshot.volatilityPct)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Surface(
                                color = tradingColors.surfaceCanvas,
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, tradingColors.cardBorder),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("indicator_telemetry_row")
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "ADX ${String.format("%.1f", snapshot.adx)} (+DI ${String.format("%.0f", snapshot.plusDi)}/-DI ${String.format("%.0f", snapshot.minusDi)})",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = tradingColors.cyan
                                    )
                                    Text(
                                        text = "Stoch ${String.format("%.0f", snapshot.stochasticK)}/${String.format("%.0f", snapshot.stochasticD)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = if (snapshot.vwapReliable) {
                                            "VWAP ${if (snapshot.vwap >= 100.0) String.format("%.2f", snapshot.vwap) else String.format("%.5f", snapshot.vwap)}"
                                        } else {
                                            "VWAP N/A"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (snapshot.vwapReliable) tradingColors.bullish else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }

                        if (signal.supportingEvidence.isNotEmpty()) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = "หลักฐานสนับสนุน",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = tradingColors.bullish
                                )
                                signal.supportingEvidence.take(3).forEach { ev ->
                                    Text(
                                        text = "• $ev",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        }

                        if (signal.contradictingEvidence.isNotEmpty()) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = "ข้อควรระวัง / สัญญาณคัดค้าน",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = tradingColors.warning
                                )
                                signal.contradictingEvidence.take(2).forEach { ev ->
                                    Text(
                                        text = "• $ev",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }

                        Text(
                            text = signal.riskAssessment,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        // 5. Automated Execution Engine & Risk Gate Card
        item {
            val risk = terminalState.riskValidation
            Surface(
                color = tradingColors.surfaceElevated,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(
                    1.dp,
                    if (risk.allowed) tradingColors.cardBorder else tradingColors.bearish.copy(alpha = 0.55f)
                ),
                modifier = Modifier.fillMaxWidth()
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
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Bolt,
                                contentDescription = "Auto Trade",
                                tint = if (riskPolicy.autoTradeEnabled) tradingColors.bullish else tradingColors.cyan
                            )
                            Column {
                                Text(
                                    text = "Auto-Trading Engine (${mode.label})",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "${terminalState.selectedInstrument} (${terminalState.selectedTimeframe.code}) • ${activeSelectedMlModel.displayName} • วงเงิน $${String.format("%.0f", activeStrategy.tradeAmount)} • เหลือ ${risk.remainingDailyTrades} ไม้",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        Switch(
                            checked = riskPolicy.autoTradeEnabled,
                            enabled = !isCripsyReadOnly,
                            onCheckedChange = { checked ->
                                if (checked) {
                                    showAutoTradeWarningDialog = true
                                } else {
                                    onToggleAutoTrade(false)
                                }
                            },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = tradingColors.surfaceCanvas,
                                checkedTrackColor = tradingColors.bullish
                            ),
                            modifier = Modifier.testTag("auto_trade_switch")
                        )
                    }

                    // 11-stage Pipeline Status Indicator
                    Surface(
                        color = tradingColors.surfaceCanvas,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "Execution Lifecycle (${terminalState.executionStage.stepNumber}/11)",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = tradingColors.cyan
                                )
                                Text(
                                    text = terminalState.executionStage.titleTh,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            LinearProgressIndicator(
                                progress = {
                                    if (terminalState.executionStage == ExecutionStage.IDLE) 0f
                                    else terminalState.executionStage.stepNumber / 11f
                                },
                                color = tradingColors.bullish,
                                trackColor = tradingColors.cardBorder,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(5.dp)
                                    .clip(RoundedCornerShape(4.dp))
                            )
                            if (!terminalState.lastOrderCorrelationId.isNullOrBlank()) {
                                Text(
                                    text = "Correlation: ${terminalState.lastOrderCorrelationId} • Lifecycle: ${terminalState.lastOrderLifecycleState?.name ?: "SETTLED"}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    // Risk Guard status row
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (risk.allowed) Icons.Rounded.CheckCircle else Icons.Rounded.Shield,
                            contentDescription = "Risk Status",
                            tint = if (risk.allowed) tradingColors.bullish else tradingColors.bearish,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = risk.reason,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (risk.allowed) tradingColors.bullish else tradingColors.bearish
                        )
                    }

                    // Manual Execution Controls (gated by Risk Engine)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = { onManualTrade(TradeDirection.CALL) },
                            enabled = !isCripsyReadOnly && !terminalState.isOrderInFlight && !riskPolicy.emergencyStopped,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = tradingColors.bullish,
                                contentColor = tradingColors.surfaceCanvas
                            ),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("manual_call_button")
                        ) {
                            Icon(Icons.Rounded.ArrowUpward, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(if (mode == ExecutionMode.LIVE) "LIVE CALL" else "PRACTICE CALL", fontWeight = FontWeight.Bold)
                        }

                        Button(
                            onClick = { onManualTrade(TradeDirection.PUT) },
                            enabled = !isCripsyReadOnly && !terminalState.isOrderInFlight && !riskPolicy.emergencyStopped,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = tradingColors.bearish,
                                contentColor = MaterialTheme.colorScheme.onError
                            ),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("manual_put_button")
                        ) {
                            Icon(Icons.Rounded.ArrowDownward, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(if (mode == ExecutionMode.LIVE) "LIVE PUT" else "PRACTICE PUT", fontWeight = FontWeight.Bold)
                        }
                    }

                    OutlinedButton(
                        onClick = { onManualTrade(null) },
                        enabled = !isCripsyConnector && !terminalState.isOrderInFlight && !riskPolicy.emergencyStopped,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, tradingColors.cyan.copy(alpha = 0.6f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("run_ai_cycle_button")
                    ) {
                        Icon(Icons.Rounded.PauseCircle, contentDescription = null, tint = tradingColors.cyan, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "รันโมเดล ${activeSelectedMlModel.displayName} + ส่งคำสั่ง Practice",
                            color = tradingColors.cyan,
                            style = MaterialTheme.typography.labelLarge
                        )
                    }

                    val feedbackText = terminalState.lastOrderFeedback
                    if (!feedbackText.isNullOrBlank()) {
                        val isErrorFeedback = feedbackText.contains("ไม่สำเร็จ") ||
                            feedbackText.contains("ปฏิเสธ") ||
                            feedbackText.contains("ผิดพลาด") ||
                            feedbackText.contains("ระงับ") ||
                            feedbackText.contains("NO TRADE") ||
                            feedbackText.contains("ไม่พอ") ||
                            feedbackText.contains("ไม่พร้อม")
                        val feedbackBg = if (isErrorFeedback) tradingColors.warningContainer else tradingColors.bullishContainer
                        val feedbackTint = if (isErrorFeedback) tradingColors.warning else tradingColors.bullish
                        Surface(
                            color = feedbackBg,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, feedbackTint.copy(alpha = 0.45f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("order_feedback_banner")
                        ) {
                            Text(
                                text = feedbackText,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                            )
                        }
                    }
                }
            }
        }
        item {
            val visibleLogs = terminalState.terminalLogs
                .filter { it.level.priority >= terminalState.terminalLogLevel.priority }
                .takeLast(80)
                .asReversed()
            Surface(
                color = tradingColors.surfaceElevated,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, tradingColors.cardBorder),
                modifier = Modifier.fillMaxWidth().testTag("terminal_log_panel")
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("TERMINAL LOG • LOCAL", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = tradingColors.cyan)
                            Text("${terminalState.terminalLogs.size} events • memory buffer 300", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        TextButton(
                            onClick = onClearTerminalLogs,
                            enabled = terminalState.terminalLogs.isNotEmpty(),
                            modifier = Modifier.testTag("terminal_log_clear")
                        ) {
                            Text("Clear")
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        TerminalLogLevel.entries.forEach { level ->
                            FilterChip(
                                selected = terminalState.terminalLogLevel == level,
                                onClick = { onSetTerminalLogLevel(level) },
                                label = { Text(level.label) },
                                modifier = Modifier.testTag("terminal_log_level_${level.name.lowercase()}")
                            )
                        }
                    }
                    if (visibleLogs.isEmpty()) {
                        Text(
                            "ไม่มี Log ในระดับที่เลือก",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        visibleLogs.forEach { entry ->
                            val tint = when (entry.level) {
                                TerminalLogLevel.DEBUG -> MaterialTheme.colorScheme.onSurfaceVariant
                                TerminalLogLevel.INFO -> tradingColors.cyan
                                TerminalLogLevel.WARNING -> tradingColors.warning
                                TerminalLogLevel.ERROR -> tradingColors.bearish
                            }
                            Column(
                                modifier = Modifier.fillMaxWidth().testTag("terminal_log_entry_${entry.id}"),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.getDefault())
                                            .format(java.util.Date(entry.timestampMillis)),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
                                    )
                                    Text(
                                        "${entry.level.label} • ${entry.source}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = tint,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                Text(
                                    entry.message,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MetricProgressBox(
    title: String,
    valueLabel: String,
    progress: Float,
    barColor: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier
) {
    val tradingColors = LocalTradingColors.current
    Surface(
        color = tradingColors.surfaceCanvas,
        shape = RoundedCornerShape(10.dp),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(title, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(valueLabel, style = MaterialTheme.typography.labelMedium, color = barColor)
            }
            LinearProgressIndicator(
                progress = { progress.coerceIn(0f, 1f) },
                color = barColor,
                trackColor = tradingColors.cardBorder,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(4.dp))
            )
        }
    }
}
