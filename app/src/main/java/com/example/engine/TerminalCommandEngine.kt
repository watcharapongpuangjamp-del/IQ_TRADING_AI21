package com.example.engine

import com.example.model.SUPPORTED_INSTRUMENTS
import com.example.model.TerminalCommandCategory
import com.example.model.TerminalCommandSpec
import com.example.model.Timeframe
import com.example.model.TradeDirection
import com.example.model.TradingInvestmentMode

sealed interface ParsedTerminalCommand {
    data class Help(val topic: String? = null) : ParsedTerminalCommand
    data object Status : ParsedTerminalCommand
    data object Clear : ParsedTerminalCommand
    data object History : ParsedTerminalCommand
    data object Diagnostics : ParsedTerminalCommand
    data object DryRun : ParsedTerminalCommand

    data class SetAsset(val symbol: String) : ParsedTerminalCommand
    data object ListAssets : ParsedTerminalCommand
    data class SetTimeframe(val timeframe: Timeframe) : ParsedTerminalCommand
    data class SetInvestmentMode(val mode: TradingInvestmentMode) : ParsedTerminalCommand
    data object Analyze : ParsedTerminalCommand
    data object Signal : ParsedTerminalCommand

    data class PlaceOrder(
        val direction: TradeDirection?,
        val amountOverride: Double? = null
    ) : ParsedTerminalCommand
    data class SetStake(val amount: Double) : ParsedTerminalCommand
    data class AutoTrade(val action: String) : ParsedTerminalCommand
    data class Reconcile(val orderId: String? = null) : ParsedTerminalCommand

    data class StrategyCmd(val arg: String?) : ParsedTerminalCommand
    data class MlCmd(val subCommand: String, val arg: String? = null) : ParsedTerminalCommand
    data class BacktestCmd(
        val strategyId: String? = null,
        val timeframe: Timeframe? = null,
        val stakeAmount: Double? = null
    ) : ParsedTerminalCommand

    data class RiskCmd(
        val subCommand: String,
        val key: String? = null,
        val value: Double? = null
    ) : ParsedTerminalCommand
    data object EmergencyStop : ParsedTerminalCommand
    data object ResumeTrading : ParsedTerminalCommand

    data object Balance : ParsedTerminalCommand
    data object Sync : ParsedTerminalCommand
    data class Journal(val limit: Int = 8) : ParsedTerminalCommand
    data class ReplayCmd(val action: String, val steps: Int = 1) : ParsedTerminalCommand
    data class NotifyCmd(val action: String) : ParsedTerminalCommand
    data class ExecModeCmd(val mode: String) : ParsedTerminalCommand

    data class Invalid(val commandName: String, val reason: String) : ParsedTerminalCommand
}

object TerminalCommandEngine {

    val COMMAND_CATALOG: List<TerminalCommandSpec> = listOf(
        // System
        TerminalCommandSpec("help", listOf("?", "cmds", "commands"), "help [cmd]", "แสดงรายการคำสั่งทั้งหมดหรือวิธีใช้เฉพาะคำสั่ง", TerminalCommandCategory.SYSTEM),
        TerminalCommandSpec("status", listOf("sys", "info"), "status", "แสดงสถานะ Terminal, WebSocket, Asset, Mode และ Risk", TerminalCommandCategory.SYSTEM),
        TerminalCommandSpec("diag", listOf("diagnostics"), "diag", "รัน System Diagnostics ตรวจสอบระบบทั้งหมด", TerminalCommandCategory.SYSTEM),
        TerminalCommandSpec("dryrun", listOf("probe"), "dryrun", "ทดสอบ Broker Dry-Run แบบไม่ส่งคำสั่งจริง", TerminalCommandCategory.SYSTEM),
        TerminalCommandSpec("history", emptyList(), "history", "ดูประวัติคำสั่งล่าสุดที่รันใน Terminal", TerminalCommandCategory.SYSTEM),
        TerminalCommandSpec("clear", listOf("cls"), "clear", "ล้างหน้าจอ Console Log", TerminalCommandCategory.SYSTEM),

        // Market & AI
        TerminalCommandSpec("asset", listOf("pair", "symbol", "use"), "asset <symbol>", "เปลี่ยนคู่เงิน/สินทรัพย์ เช่น asset EUR/USD-OTC หรือ asset btcusd", TerminalCommandCategory.MARKET),
        TerminalCommandSpec("assets", listOf("pairs", "markets"), "assets", "แสดงรายชื่อสินทรัพย์ทั้งหมดที่รองรับพร้อม Payout %", TerminalCommandCategory.MARKET),
        TerminalCommandSpec("tf", listOf("timeframe"), "tf <1m|5m|15m>", "เปลี่ยน Timeframe กราฟและการวิเคราะห์", TerminalCommandCategory.MARKET),
        TerminalCommandSpec("mode", listOf("invest", "type"), "mode <blitz|binary|digital|future>", "เปลี่ยนโหมดการลงทุน (Blitz, Binary, Digital, Future)", TerminalCommandCategory.MARKET),
        TerminalCommandSpec("analyze", listOf("ta", "scan", "indicators"), "analyze", "แสดงค่า RSI, MACD, EMA, BB, ADX, Stoch, VWAP, Regime และ MTF", TerminalCommandCategory.MARKET),
        TerminalCommandSpec("signal", listOf("ai", "predict"), "signal", "ประเมินสัญญาณ AI ล่าสุดพร้อม Probability, Confidence และหลักฐาน", TerminalCommandCategory.MARKET),

        // Trading
        TerminalCommandSpec("call", listOf("buy", "up", "long"), "call [amount]", "ส่งคำสั่ง CALL ผ่าน Risk Gate และ Pipeline 11 ขั้นตอน", TerminalCommandCategory.TRADING),
        TerminalCommandSpec("put", listOf("sell", "down", "short"), "put [amount]", "ส่งคำสั่ง PUT ผ่าน Risk Gate และ Pipeline 11 ขั้นตอน", TerminalCommandCategory.TRADING),
        TerminalCommandSpec("trade", listOf("ai-trade", "exec"), "trade [amount]", "รัน AI Signal + ส่งคำสั่งตามสัญญาณ (CALL/PUT/NO TRADE)", TerminalCommandCategory.TRADING),
        TerminalCommandSpec("stake", listOf("amount", "size"), "stake <amount>", "ตั้งวงเงินลงทุนต่อไม้ (บันทึกใน SQLite)", TerminalCommandCategory.TRADING),
        TerminalCommandSpec("auto", listOf("autotrade"), "auto <on|off|status>", "เปิด/ปิด/ดูสถานะ Auto-Trading (เฉพาะ Simulation/Practice)", TerminalCommandCategory.TRADING),
        TerminalCommandSpec("reconcile", listOf("sync-orders"), "reconcile [orderId]", "ตรวจสอบและปิดยอดออเดอร์ที่ค้างสถานะ PENDING/UNKNOWN", TerminalCommandCategory.TRADING),

        // Strategy & ML
        TerminalCommandSpec("strategy", listOf("strat"), "strategy [list|auto|<id>]", "ดูกลยุทธ์ 8 โมดูล, เปิดโหมด Auto หรือเลือกกลยุทธ์ตาม ID", TerminalCommandCategory.STRATEGY),
        TerminalCommandSpec("ml", listOf("model"), "ml [list|use <id>|train <algo>|drift <id>]", "จัดการและสลับ ML Model สำหรับ Inference", TerminalCommandCategory.STRATEGY),
        TerminalCommandSpec("backtest", listOf("bt"), "backtest [strategyId] [tf] [stake]", "รัน Walk-Forward Backtest (Zero Look-Ahead)", TerminalCommandCategory.STRATEGY),

        // Risk Guard
        TerminalCommandSpec("risk", emptyList(), "risk [status|set <key> <val>]", "ดูหรือปรับค่า Risk Guardrails (max_trade, max_loss, max_consec, max_trades, max_exposure, cooldown)", TerminalCommandCategory.RISK),
        TerminalCommandSpec("stop", listOf("kill", "halt", "panic", "emergency-stop"), "stop", "เปิด Emergency Kill Stop ระงับการเทรดทั้งหมดทันที", TerminalCommandCategory.RISK),
        TerminalCommandSpec("resume", listOf("unlock", "reset-stop"), "resume", "ปลดล็อก Emergency Stop (ยังคง Auto-Trade ปิดเพื่อความปลอดภัย)", TerminalCommandCategory.RISK),

        // Account & Journal
        TerminalCommandSpec("balance", listOf("bal", "wallet"), "balance", "ซิงค์และแสดงยอดเงิน Practice / Simulation ปัจจุบัน", TerminalCommandCategory.ACCOUNT),
        TerminalCommandSpec("sync", listOf("ping", "reconnect"), "sync", "ซิงค์ยอด Practice และทดสอบการเชื่อมต่อ Backend/Broker", TerminalCommandCategory.ACCOUNT),
        TerminalCommandSpec("journal", listOf("trades", "pnl"), "journal [limit]", "แสดงสรุป P&L วันนี้และประวัติการเทรดล่าสุดจาก SQLite", TerminalCommandCategory.ACCOUNT),
        TerminalCommandSpec("replay", emptyList(), "replay <start|step [n]|reset|exit>", "ควบคุมโหมด Simulator Replay (Zero Look-Ahead)", TerminalCommandCategory.ACCOUNT),
        TerminalCommandSpec("notify", listOf("telegram"), "notify test", "ส่งข้อความทดสอบ Notification / Telegram", TerminalCommandCategory.ACCOUNT),
        TerminalCommandSpec("execmode", emptyList(), "execmode <simulation|demo|live>", "ตรวจสอบหรือสลับ Execution Mode (LIVE ถูกล็อกจนกว่าจะผ่าน Readiness Gate)", TerminalCommandCategory.ACCOUNT)
    )

    val QUICK_CHIPS: List<String> = listOf(
        "help",
        "status",
        "analyze",
        "signal",
        "call",
        "put",
        "trade",
        "backtest",
        "risk",
        "journal",
        "sync",
        "stop"
    )

    fun tokenize(rawInput: String): List<String> {
        val tokens = mutableListOf<String>()
        val current = StringBuilder()
        var inSingleQuotes = false
        var inDoubleQuotes = false

        for (ch in rawInput.trim()) {
            when {
                ch == '\'' && !inDoubleQuotes -> inSingleQuotes = !inSingleQuotes
                ch == '"' && !inSingleQuotes -> inDoubleQuotes = !inDoubleQuotes
                ch.isWhitespace() && !inSingleQuotes && !inDoubleQuotes -> {
                    if (current.isNotEmpty()) {
                        tokens.add(current.toString())
                        current.clear()
                    }
                }
                else -> current.append(ch)
            }
        }
        if (current.isNotEmpty()) {
            tokens.add(current.toString())
        }
        return tokens
    }

    fun resolveInstrumentSymbol(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.trim().uppercase()
            .replace("_", "/")
            .replace(" ", "")
        SUPPORTED_INSTRUMENTS.firstOrNull { it.symbol.equals(cleaned, ignoreCase = true) }?.let { return it.symbol }

        val compact = cleaned.replace("/", "")
        SUPPORTED_INSTRUMENTS.firstOrNull {
            it.symbol.replace("/", "").equals(compact, ignoreCase = true)
        }?.let { return it.symbol }

        return null
    }

    fun resolveTimeframe(raw: String?): Timeframe? {
        if (raw.isNullOrBlank()) return null
        return when (raw.trim().lowercase()) {
            "1m", "m1", "60", "60s" -> Timeframe.M1
            "5m", "m5", "300", "300s" -> Timeframe.M5
            "15m", "m15", "900", "900s" -> Timeframe.M15
            else -> null
        }
    }

    fun resolveInvestmentMode(raw: String?): TradingInvestmentMode? {
        if (raw.isNullOrBlank()) return null
        return when (raw.trim().lowercase()) {
            "blitz", "turbo", "30s" -> TradingInvestmentMode.BLITZ
            "binary", "bin", "options" -> TradingInvestmentMode.BINARY
            "digital", "dig" -> TradingInvestmentMode.DIGITAL
            "future", "futures", "fx", "cfd" -> TradingInvestmentMode.FUTURE
            else -> null
        }
    }

    fun parse(rawInput: String): ParsedTerminalCommand {
        val trimmed = rawInput.trim().removePrefix("/").removePrefix(">").trim()
        if (trimmed.isEmpty()) {
            return ParsedTerminalCommand.Invalid("", "กรุณาพิมพ์คำสั่ง (พิมพ์ 'help' เพื่อดูคำสั่งทั้งหมด)")
        }

        val tokens = tokenize(trimmed)
        if (tokens.isEmpty()) {
            return ParsedTerminalCommand.Invalid("", "กรุณาพิมพ์คำสั่ง (พิมพ์ 'help' เพื่อดูคำสั่งทั้งหมด)")
        }

        val cmd = tokens[0].lowercase()
        val args = tokens.drop(1)

        return when (cmd) {
            "help", "?", "cmds", "commands" -> ParsedTerminalCommand.Help(args.firstOrNull()?.lowercase())
            "status", "sys", "info" -> ParsedTerminalCommand.Status
            "clear", "cls" -> ParsedTerminalCommand.Clear
            "history" -> ParsedTerminalCommand.History
            "diag", "diagnostics" -> ParsedTerminalCommand.Diagnostics
            "dryrun", "probe" -> ParsedTerminalCommand.DryRun

            "asset", "pair", "symbol", "use" -> {
                val rawSym = args.firstOrNull()
                    ?: return ParsedTerminalCommand.Invalid(cmd, "ระบุสินทรัพย์ เช่น asset EUR/USD หรือ asset eurusd-otc")
                val resolved = resolveInstrumentSymbol(rawSym)
                    ?: return ParsedTerminalCommand.Invalid(
                        cmd,
                        "ไม่รู้จักสินทรัพย์ '$rawSym' • รองรับ: ${SUPPORTED_INSTRUMENTS.joinToString(", ") { it.symbol }}"
                    )
                ParsedTerminalCommand.SetAsset(resolved)
            }

            "assets", "pairs", "markets" -> ParsedTerminalCommand.ListAssets

            "tf", "timeframe" -> {
                val rawTf = args.firstOrNull()
                    ?: return ParsedTerminalCommand.Invalid(cmd, "ระบุ Timeframe: tf 1m | tf 5m | tf 15m")
                val resolved = resolveTimeframe(rawTf)
                    ?: return ParsedTerminalCommand.Invalid(cmd, "Timeframe '$rawTf' ไม่ถูกต้อง (ใช้ได้: 1m, 5m, 15m)")
                ParsedTerminalCommand.SetTimeframe(resolved)
            }

            "mode", "invest", "type" -> {
                val rawMode = args.firstOrNull()
                    ?: return ParsedTerminalCommand.Invalid(cmd, "ระบุโหมด: mode blitz | binary | digital | future")
                val resolved = resolveInvestmentMode(rawMode)
                    ?: return ParsedTerminalCommand.Invalid(cmd, "ไม่รู้จักโหมด '$rawMode' (ใช้ได้: blitz, binary, digital, future)")
                ParsedTerminalCommand.SetInvestmentMode(resolved)
            }

            "analyze", "ta", "scan", "indicators" -> ParsedTerminalCommand.Analyze
            "signal", "ai", "predict" -> ParsedTerminalCommand.Signal

            "call", "buy", "up", "long" -> parseOrderAmount(cmd, TradeDirection.CALL, args.firstOrNull())
            "put", "sell", "down", "short" -> parseOrderAmount(cmd, TradeDirection.PUT, args.firstOrNull())
            "trade", "ai-trade", "exec" -> parseOrderAmount(cmd, null, args.firstOrNull())

            "stake", "amount", "size" -> {
                val amt = args.firstOrNull()?.removePrefix("$")?.toDoubleOrNull()
                if (amt == null || amt <= 0.0 || amt.isNaN() || amt.isInfinite()) {
                    ParsedTerminalCommand.Invalid(cmd, "ระบุจำนวนเงินที่ถูกต้อง เช่น stake 25")
                } else {
                    ParsedTerminalCommand.SetStake(amt)
                }
            }

            "auto", "autotrade" -> {
                val act = args.firstOrNull()?.lowercase() ?: "status"
                if (act !in setOf("on", "off", "enable", "disable", "status", "true", "false")) {
                    ParsedTerminalCommand.Invalid(cmd, "ใช้: auto on | auto off | auto status")
                } else {
                    ParsedTerminalCommand.AutoTrade(act)
                }
            }

            "reconcile", "sync-orders" -> ParsedTerminalCommand.Reconcile(args.firstOrNull())

            "strategy", "strat" -> ParsedTerminalCommand.StrategyCmd(args.firstOrNull())

            "ml", "model" -> {
                val sub = args.firstOrNull()?.lowercase() ?: "list"
                val arg = args.getOrNull(1)
                ParsedTerminalCommand.MlCmd(sub, arg)
            }

            "backtest", "bt" -> {
                var stratArg: String? = null
                var tfArg: Timeframe? = null
                var stakeArg: Double? = null
                for (token in args) {
                    val maybeTf = resolveTimeframe(token)
                    val maybeStake = token.removePrefix("$").toDoubleOrNull()
                    when {
                        maybeTf != null -> tfArg = maybeTf
                        maybeStake != null && maybeStake > 0.0 -> stakeArg = maybeStake
                        stratArg == null -> stratArg = token
                    }
                }
                ParsedTerminalCommand.BacktestCmd(
                    strategyId = stratArg,
                    timeframe = tfArg,
                    stakeAmount = stakeArg
                )
            }

            "risk" -> {
                val sub = args.firstOrNull()?.lowercase() ?: "status"
                if (sub == "status") {
                    ParsedTerminalCommand.RiskCmd("status")
                } else if (sub == "set") {
                    val key = args.getOrNull(1)?.lowercase()
                    val valNum = args.getOrNull(2)?.removePrefix("$")?.toDoubleOrNull()
                    if (key.isNullOrBlank() || valNum == null || valNum.isNaN() || valNum.isInfinite()) {
                        ParsedTerminalCommand.Invalid(
                            cmd,
                            "ใช้: risk set <max_trade|max_loss|max_consec|max_trades|max_exposure|cooldown> <value>"
                        )
                    } else {
                        ParsedTerminalCommand.RiskCmd("set", key, valNum)
                    }
                } else {
                    ParsedTerminalCommand.Invalid(cmd, "ใช้: risk status | risk set <key> <value>")
                }
            }

            "stop", "kill", "halt", "panic", "emergency-stop" -> ParsedTerminalCommand.EmergencyStop
            "resume", "unlock", "reset-stop" -> ParsedTerminalCommand.ResumeTrading

            "balance", "bal", "wallet" -> ParsedTerminalCommand.Balance
            "sync", "ping", "reconnect" -> ParsedTerminalCommand.Sync

            "journal", "trades", "pnl" -> {
                val limit = args.firstOrNull()?.toIntOrNull()?.coerceIn(1, 50) ?: 8
                ParsedTerminalCommand.Journal(limit)
            }

            "replay" -> {
                val action = args.firstOrNull()?.lowercase() ?: "start"
                val steps = args.getOrNull(1)?.toIntOrNull()?.coerceIn(1, 50) ?: 1
                if (action !in setOf("start", "step", "reset", "exit", "stop")) {
                    ParsedTerminalCommand.Invalid(cmd, "ใช้: replay start | replay step [n] | replay reset | replay exit")
                } else {
                    ParsedTerminalCommand.ReplayCmd(action, steps)
                }
            }

            "notify", "telegram" -> {
                val action = args.firstOrNull()?.lowercase() ?: "test"
                ParsedTerminalCommand.NotifyCmd(action)
            }

            "execmode" -> {
                val target = args.firstOrNull()?.lowercase() ?: "status"
                ParsedTerminalCommand.ExecModeCmd(target)
            }

            else -> ParsedTerminalCommand.Invalid(
                cmd,
                "ไม่พบคำสั่ง '$cmd' • พิมพ์ 'help' เพื่อดูรายการคำสั่งทั้งหมด (${COMMAND_CATALOG.size} คำสั่ง)"
            )
        }
    }

    private fun parseOrderAmount(
        cmd: String,
        direction: TradeDirection?,
        rawAmount: String?
    ): ParsedTerminalCommand {
        if (rawAmount == null) {
            return ParsedTerminalCommand.PlaceOrder(direction, null)
        }
        val parsed = rawAmount.removePrefix("$").toDoubleOrNull()
        return if (parsed == null || parsed <= 0.0 || parsed.isNaN() || parsed.isInfinite()) {
            ParsedTerminalCommand.Invalid(cmd, "วงเงินไม่ถูกต้อง '$rawAmount' (ตัวอย่าง: $cmd 25)")
        } else {
            ParsedTerminalCommand.PlaceOrder(direction, parsed)
        }
    }

    fun autocompleteSuggestions(prefixInput: String): List<TerminalCommandSpec> {
        val clean = prefixInput.trim().removePrefix("/").removePrefix(">").trim()
        if (clean.isEmpty()) return COMMAND_CATALOG.take(8)
        val firstWord = clean.substringBefore(" ").lowercase()
        return COMMAND_CATALOG.filter { spec ->
            spec.command.startsWith(firstWord) || spec.aliases.any { it.startsWith(firstWord) }
        }.take(6)
    }

    fun findCommandSpec(name: String?): TerminalCommandSpec? {
        if (name.isNullOrBlank()) return null
        val lower = name.trim().lowercase()
        return COMMAND_CATALOG.firstOrNull { spec ->
            spec.command == lower || lower in spec.aliases
        }
    }
}
