package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.model.RiskPolicy
import com.example.model.StrategyConfig

@Composable
fun DevAdvancedConfigScreen(
    strategy: StrategyConfig,
    riskPolicy: RiskPolicy,
    onSaveStrategy: (StrategyConfig) -> Unit,
    onSaveRiskPolicy: (RiskPolicy) -> Unit,
    modifier: Modifier = Modifier
) {
    key(strategy.id, strategy.updatedAtMillis, riskPolicy.updatedAtMillis) {
        var tradeAmount by remember { mutableStateOf(strategy.tradeAmount.toString()) }
        var expiry by remember { mutableStateOf(strategy.expirySeconds.toString()) }
        var minConfidence by remember { mutableStateOf(strategy.minConfidence.toString()) }
        var rsiPeriod by remember { mutableStateOf(strategy.rsiPeriod.toString()) }
        var rsiOversold by remember { mutableStateOf(strategy.rsiOversold.toString()) }
        var rsiOverbought by remember { mutableStateOf(strategy.rsiOverbought.toString()) }
        var emaFast by remember { mutableStateOf(strategy.emaFast.toString()) }
        var emaSlow by remember { mutableStateOf(strategy.emaSlow.toString()) }
        var macdFast by remember { mutableStateOf(strategy.macdFast.toString()) }
        var macdSlow by remember { mutableStateOf(strategy.macdSlow.toString()) }
        var macdSignal by remember { mutableStateOf(strategy.macdSignal.toString()) }
        var bbPeriod by remember { mutableStateOf(strategy.bbPeriod.toString()) }
        var bbStdDev by remember { mutableStateOf(strategy.bbStdDev.toString()) }

        var maxTradeAmount by remember { mutableStateOf(riskPolicy.maxTradeAmount.toString()) }
        var maxDailyLoss by remember { mutableStateOf(riskPolicy.maxDailyLoss.toString()) }
        var maxConsecutiveLosses by remember { mutableStateOf(riskPolicy.maxConsecutiveLosses.toString()) }
        var maxDailyTrades by remember { mutableStateOf(riskPolicy.maxDailyTrades.toString()) }
        var maxExposure by remember { mutableStateOf(riskPolicy.maxPortfolioExposure.toString()) }
        var cooldown by remember { mutableStateOf(riskPolicy.cooldownMinutes.toString()) }

        val parsedTradeAmount = tradeAmount.toDoubleOrNull()
        val parsedExpiry = expiry.toIntOrNull()
        val parsedConfidence = minConfidence.toIntOrNull()
        val parsedRsiPeriod = rsiPeriod.toIntOrNull()
        val parsedOversold = rsiOversold.toIntOrNull()
        val parsedOverbought = rsiOverbought.toIntOrNull()
        val parsedEmaFast = emaFast.toIntOrNull()
        val parsedEmaSlow = emaSlow.toIntOrNull()
        val parsedMacdFast = macdFast.toIntOrNull()
        val parsedMacdSlow = macdSlow.toIntOrNull()
        val parsedMacdSignal = macdSignal.toIntOrNull()
        val parsedBbPeriod = bbPeriod.toIntOrNull()
        val parsedBbStdDev = bbStdDev.toDoubleOrNull()

        val parsedMaxTrade = maxTradeAmount.toDoubleOrNull()
        val parsedDailyLoss = maxDailyLoss.toDoubleOrNull()
        val parsedConsecutive = maxConsecutiveLosses.toIntOrNull()
        val parsedDailyTrades = maxDailyTrades.toIntOrNull()
        val parsedExposure = maxExposure.toDoubleOrNull()
        val parsedCooldown = cooldown.toIntOrNull()

        val strategyValid = parsedTradeAmount != null && parsedTradeAmount > 0.0 &&
            parsedExpiry != null && parsedExpiry in 30..3600 &&
            parsedConfidence != null && parsedConfidence in 1..100 &&
            parsedRsiPeriod != null && parsedRsiPeriod in 2..100 &&
            parsedOversold != null && parsedOverbought != null &&
            parsedOversold in 1..49 && parsedOverbought in 51..99 && parsedOversold < parsedOverbought &&
            parsedEmaFast != null && parsedEmaSlow != null && parsedEmaFast in 2..200 &&
            parsedEmaSlow in 3..500 && parsedEmaFast < parsedEmaSlow &&
            parsedMacdFast != null && parsedMacdSlow != null && parsedMacdSignal != null &&
            parsedMacdFast in 2..100 && parsedMacdSlow in 3..200 && parsedMacdSignal in 2..100 &&
            parsedMacdFast < parsedMacdSlow &&
            parsedBbPeriod != null && parsedBbPeriod in 5..200 &&
            parsedBbStdDev != null && parsedBbStdDev in 0.5..5.0

        val riskValid = parsedMaxTrade != null && parsedMaxTrade > 0.0 &&
            parsedDailyLoss != null && parsedDailyLoss > 0.0 &&
            parsedConsecutive != null && parsedConsecutive in 1..20 &&
            parsedDailyTrades != null && parsedDailyTrades in 1..500 &&
            parsedExposure != null && parsedExposure >= parsedMaxTrade &&
            parsedCooldown != null && parsedCooldown in 0..1440

        Column(
            modifier = modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("DEV / Advanced Configuration", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text("ปรับค่ากลยุทธ์ ตัวชี้วัด และ Risk Guard แบบละเอียด • บันทึกลงฐานข้อมูลภายในเครื่อง", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("โหมด LIVE ยังคงถูกล็อก การปรับค่านี้ไม่อนุญาตให้ส่งคำสั่ง LIVE", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error)
            }

            ConfigSection("STRATEGY & EXECUTION") {
                ConfigField("Trade amount (Practice)", tradeAmount, { tradeAmount = it }, "เงินต่อคำสั่ง")
                ConfigField("Expiry seconds", expiry, { expiry = it }, "30–3600 วินาที")
                ConfigField("Minimum model confidence (%)", minConfidence, { minConfidence = it }, "1–100")
            }

            ConfigSection("RSI PARAMETERS") {
                ConfigField("RSI period", rsiPeriod, { rsiPeriod = it }, "2–100")
                ConfigField("RSI oversold", rsiOversold, { rsiOversold = it }, "1–49")
                ConfigField("RSI overbought", rsiOverbought, { rsiOverbought = it }, "51–99")
            }

            ConfigSection("EMA / MACD / BOLLINGER") {
                ConfigField("EMA fast", emaFast, { emaFast = it })
                ConfigField("EMA slow", emaSlow, { emaSlow = it })
                ConfigField("MACD fast", macdFast, { macdFast = it })
                ConfigField("MACD slow", macdSlow, { macdSlow = it })
                ConfigField("MACD signal", macdSignal, { macdSignal = it })
                ConfigField("Bollinger period", bbPeriod, { bbPeriod = it })
                ConfigField("Bollinger standard deviation", bbStdDev, { bbStdDev = it }, "0.5–5.0")
            }

            ConfigSection("RISK GUARD LIMITS") {
                ConfigField("Maximum amount per trade", maxTradeAmount, { maxTradeAmount = it })
                ConfigField("Maximum daily loss", maxDailyLoss, { maxDailyLoss = it })
                ConfigField("Maximum consecutive losses", maxConsecutiveLosses, { maxConsecutiveLosses = it })
                ConfigField("Maximum trades per day", maxDailyTrades, { maxDailyTrades = it })
                ConfigField("Maximum portfolio exposure", maxExposure, { maxExposure = it })
                ConfigField("Loss cooldown (minutes)", cooldown, { cooldown = it }, "0–1440")
            }

            if (!strategyValid || !riskValid) {
                Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.medium) {
                    Text(
                        "ค่าบางรายการไม่ถูกต้อง: ตรวจสอบช่วงตัวเลข, EMA Fast < EMA Slow, MACD Fast < MACD Slow, RSI Oversold < Overbought และ Exposure ต้องไม่น้อยกว่า Max Trade",
                        modifier = Modifier.padding(12.dp),
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = {
                        onSaveStrategy(strategy.copy(
                            tradeAmount = parsedTradeAmount!!,
                            expirySeconds = parsedExpiry!!,
                            minConfidence = parsedConfidence!!,
                            rsiPeriod = parsedRsiPeriod!!,
                            rsiOversold = parsedOversold!!,
                            rsiOverbought = parsedOverbought!!,
                            emaFast = parsedEmaFast!!,
                            emaSlow = parsedEmaSlow!!,
                            macdFast = parsedMacdFast!!,
                            macdSlow = parsedMacdSlow!!,
                            macdSignal = parsedMacdSignal!!,
                            bbPeriod = parsedBbPeriod!!,
                            bbStdDev = parsedBbStdDev!!
                        ))
                    },
                    enabled = strategyValid,
                    modifier = Modifier.weight(1f)
                ) { Text("Save Strategy") }

                Button(
                    onClick = {
                        onSaveRiskPolicy(riskPolicy.copy(
                            maxTradeAmount = parsedMaxTrade!!,
                            maxDailyLoss = parsedDailyLoss!!,
                            maxConsecutiveLosses = parsedConsecutive!!,
                            maxDailyTrades = parsedDailyTrades!!,
                            maxPortfolioExposure = parsedExposure!!,
                            cooldownMinutes = parsedCooldown!!
                        ))
                    },
                    enabled = riskValid,
                    modifier = Modifier.weight(1f)
                ) { Text("Save Risk") }
            }

            Text("ค่าที่บันทึกจะถูกใช้โดย Strategy Engine และ Risk Management Engine หลัง Repository ยืนยันการบันทึก", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ConfigSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
            content()
        }
    }
}

@Composable
private fun ConfigField(label: String, value: String, onValueChange: (String) -> Unit, supporting: String = "") {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        supportingText = if (supporting.isNotBlank()) ({ Text(supporting) }) else null,
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
}
