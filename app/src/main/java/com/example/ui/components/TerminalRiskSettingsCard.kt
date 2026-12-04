package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.model.AutoTradeGuardState
import com.example.model.AutoTradeGuardStatus
import com.example.model.RiskPolicy
import com.example.ui.theme.LocalTradingColors
import kotlin.math.roundToInt

private data class RiskPreset(
    val id: String,
    val label: String,
    val dailyLoss: Double,
    val maxDrawdown: Double
)

private val PRACTICE_RISK_PRESETS = listOf(
    RiskPreset("conservative", "Conservative ($100 / $150)", 100.0, 150.0),
    RiskPreset("balanced", "Balanced ($250 / $350)", 250.0, 350.0),
    RiskPreset("growth", "Growth ($500 / $750)", 500.0, 750.0)
)

@Composable
fun TerminalRiskSettingsCard(
    riskPolicy: RiskPolicy,
    autoTradeGuard: AutoTradeGuardState,
    onSaveRiskPolicy: (RiskPolicy) -> Unit,
    modifier: Modifier = Modifier
) {
    val tradingColors = LocalTradingColors.current

    var dailyLossInput by remember(riskPolicy.maxDailyLoss, riskPolicy.updatedAtMillis) {
        mutableStateOf(formatRiskInput(riskPolicy.maxDailyLoss))
    }
    var maxDrawdownInput by remember(riskPolicy.maxDrawdown, riskPolicy.updatedAtMillis) {
        mutableStateOf(formatRiskInput(riskPolicy.maxDrawdown))
    }
    var savedFeedback by remember {
        mutableStateOf(false)
    }

    val parsedDailyLoss = dailyLossInput.trim().toDoubleOrNull()
    val parsedDrawdown = maxDrawdownInput.trim().toDoubleOrNull()

    val isDailyLossValid = parsedDailyLoss != null && parsedDailyLoss in 10.0..100_000.0
    val isDrawdownValid = parsedDrawdown != null && parsedDrawdown in 10.0..100_000.0
    val isFormValid = isDailyLossValid && isDrawdownValid

    val dailyLossRatio = if (riskPolicy.maxDailyLoss > 0.0) {
        (autoTradeGuard.dailyLossUsed / riskPolicy.maxDailyLoss).toFloat().coerceIn(0f, 1f)
    } else 0f
    val drawdownRatio = if (riskPolicy.maxDrawdown > 0.0) {
        (autoTradeGuard.drawdownUsed / riskPolicy.maxDrawdown).toFloat().coerceIn(0f, 1f)
    } else 0f

    val isBlocked = autoTradeGuard.status == AutoTradeGuardStatus.RISK_BLOCKED ||
        dailyLossRatio >= 1f ||
        drawdownRatio >= 1f

    val borderColor = if (isBlocked) {
        tradingColors.bearish.copy(alpha = 0.65f)
    } else {
        tradingColors.warning.copy(alpha = 0.45f)
    }

    Surface(
        color = tradingColors.surfaceElevated,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, borderColor),
        modifier = modifier
            .fillMaxWidth()
            .testTag("terminal_risk_settings_card")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Header row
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
                        imageVector = Icons.Rounded.Shield,
                        contentDescription = "Risk Settings",
                        tint = if (isBlocked) tradingColors.bearish else tradingColors.warning
                    )
                    Column {
                        Text(
                            text = "Risk Settings",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Practice Auto-Trade Capital Guardrails",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Surface(
                    color = if (isBlocked) tradingColors.bearishContainer else tradingColors.warningContainer,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(
                        1.dp,
                        (if (isBlocked) tradingColors.bearish else tradingColors.warning).copy(alpha = 0.45f)
                    )
                ) {
                    Text(
                        text = if (isBlocked) "LIMIT REACHED" else "SIM/PRACTICE",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (isBlocked) tradingColors.bearish else tradingColors.warning,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            // Live utilization meters
            Surface(
                color = tradingColors.surfaceCanvas,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, tradingColors.cardBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    UsageBudgetBar(
                        label = "Daily Loss Used",
                        usedAmount = autoTradeGuard.dailyLossUsed,
                        limitAmount = riskPolicy.maxDailyLoss,
                        ratio = dailyLossRatio
                    )
                    UsageBudgetBar(
                        label = "Peak Drawdown Used",
                        usedAmount = autoTradeGuard.drawdownUsed,
                        limitAmount = riskPolicy.maxDrawdown,
                        ratio = drawdownRatio
                    )
                }
            }

            // Quick presets
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                PRACTICE_RISK_PRESETS.forEach { preset ->
                    val selected = parsedDailyLoss == preset.dailyLoss && parsedDrawdown == preset.maxDrawdown
                    FilterChip(
                        selected = selected,
                        onClick = {
                            dailyLossInput = formatRiskInput(preset.dailyLoss)
                            maxDrawdownInput = formatRiskInput(preset.maxDrawdown)
                            savedFeedback = false
                        },
                        label = {
                            Text(
                                text = preset.label,
                                style = MaterialTheme.typography.labelSmall
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = tradingColors.warningContainer,
                            selectedLabelColor = tradingColors.warning
                        ),
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("risk_preset_${preset.id}")
                    )
                }
            }

            // Daily Loss Limit input + slider
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedTextField(
                    value = dailyLossInput,
                    onValueChange = { raw ->
                        dailyLossInput = raw.filter { it.isDigit() || it == '.' }
                        savedFeedback = false
                    },
                    label = { Text("Daily Loss Limit ($)") },
                    prefix = { Text("$") },
                    supportingText = {
                        Text(
                            text = if (isDailyLossValid && parsedDailyLoss != null) {
                                "หยุด Auto-Trade อัตโนมัติเมื่อขาดทุนสุทธิรายวันถึง $${formatRiskInput(parsedDailyLoss)}"
                            } else {
                                "กรุณาระบุค่าระหว่าง $10 ถึง $100,000"
                            }
                        )
                    },
                    isError = !isDailyLossValid,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = tradingColors.warning,
                        unfocusedBorderColor = tradingColors.cardBorder,
                        focusedLabelColor = tradingColors.warning
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("risk_daily_loss_input")
                )
                Slider(
                    value = (parsedDailyLoss ?: riskPolicy.maxDailyLoss).toFloat().coerceIn(25f, 2500f),
                    onValueChange = { value ->
                        val rounded = (value / 5f).roundToInt() * 5.0
                        dailyLossInput = formatRiskInput(rounded.coerceAtLeast(10.0))
                        savedFeedback = false
                    },
                    valueRange = 25f..2500f,
                    colors = SliderDefaults.colors(
                        thumbColor = tradingColors.warning,
                        activeTrackColor = tradingColors.warning
                    ),
                    modifier = Modifier.testTag("risk_daily_loss_slider")
                )
            }

            // Max Drawdown input + slider
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedTextField(
                    value = maxDrawdownInput,
                    onValueChange = { raw ->
                        maxDrawdownInput = raw.filter { it.isDigit() || it == '.' }
                        savedFeedback = false
                    },
                    label = { Text("Maximum Drawdown ($)") },
                    prefix = { Text("$") },
                    supportingText = {
                        Text(
                            text = if (isDrawdownValid && parsedDrawdown != null) {
                                "ล็อกคำสั่งทั้งหมดเมื่อ Peak Drawdown แตะ $${formatRiskInput(parsedDrawdown)}"
                            } else {
                                "กรุณาระบุค่าระหว่าง $10 ถึง $100,000"
                            }
                        )
                    },
                    isError = !isDrawdownValid,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = tradingColors.cyan,
                        unfocusedBorderColor = tradingColors.cardBorder,
                        focusedLabelColor = tradingColors.cyan
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("risk_max_drawdown_input")
                )
                Slider(
                    value = (parsedDrawdown ?: riskPolicy.maxDrawdown).toFloat().coerceIn(25f, 3500f),
                    onValueChange = { value ->
                        val rounded = (value / 5f).roundToInt() * 5.0
                        maxDrawdownInput = formatRiskInput(rounded.coerceAtLeast(10.0))
                        savedFeedback = false
                    },
                    valueRange = 25f..3500f,
                    colors = SliderDefaults.colors(
                        thumbColor = tradingColors.cyan,
                        activeTrackColor = tradingColors.cyan
                    ),
                    modifier = Modifier.testTag("risk_max_drawdown_slider")
                )
            }

            AnimatedVisibility(
                visible = isFormValid && parsedDrawdown != null && parsedDailyLoss != null && parsedDrawdown < parsedDailyLoss
            ) {
                Surface(
                    color = tradingColors.warningContainer,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, tradingColors.warning.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "หมายเหตุ: Maximum Drawdown ต่ำกว่า Daily Loss Limit — ระบบจะตัดหยุดตามเพดานที่ถึงก่อน",
                        style = MaterialTheme.typography.labelSmall,
                        color = tradingColors.warning,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                    )
                }
            }

            Button(
                onClick = {
                    val daily = parsedDailyLoss ?: return@Button
                    val dd = parsedDrawdown ?: return@Button
                    onSaveRiskPolicy(
                        riskPolicy.copy(
                            maxDailyLoss = daily.coerceIn(10.0, 100_000.0),
                            maxDrawdown = dd.coerceIn(10.0, 100_000.0)
                        )
                    )
                    savedFeedback = true
                },
                enabled = isFormValid,
                colors = ButtonDefaults.buttonColors(
                    containerColor = tradingColors.warning,
                    contentColor = tradingColors.surfaceCanvas
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("save_terminal_risk_settings_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.Save,
                    contentDescription = "Save Risk Settings",
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Save Risk Settings",
                    fontWeight = FontWeight.Bold
                )
            }

            AnimatedVisibility(visible = savedFeedback) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.testTag("risk_settings_saved_banner")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = "Saved",
                        tint = tradingColors.bullish,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "บันทึก Daily Loss ($${formatRiskInput(riskPolicy.maxDailyLoss)}) และ Max Drawdown ($${formatRiskInput(riskPolicy.maxDrawdown)}) สำหรับ Practice Auto-Trade แล้ว",
                        style = MaterialTheme.typography.labelSmall,
                        color = tradingColors.bullish
                    )
                }
            }
        }
    }
}

@Composable
private fun UsageBudgetBar(
    label: String,
    usedAmount: Double,
    limitAmount: Double,
    ratio: Float
) {
    val tradingColors = LocalTradingColors.current
    val barColor = when {
        ratio >= 0.85f -> tradingColors.bearish
        ratio >= 0.60f -> tradingColors.warning
        else -> tradingColors.bullish
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "$${String.format("%.2f", usedAmount)} / $${String.format("%.2f", limitAmount)}",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = barColor
            )
        }
        LinearProgressIndicator(
            progress = { ratio.coerceIn(0f, 1f) },
            color = barColor,
            trackColor = tradingColors.cardBorder,
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(4.dp))
        )
    }
}

private fun formatRiskInput(value: Double): String =
    if (value % 1.0 == 0.0) value.roundToInt().toString()
    else String.format("%.2f", value)
