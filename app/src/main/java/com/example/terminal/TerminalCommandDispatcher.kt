package com.example.terminal

import com.example.model.SUPPORTED_INSTRUMENTS
import com.example.model.Timeframe
import com.example.model.TradeDirection
import com.example.viewmodel.TerminalUiState

/**
 * A deliberately small allow-list command surface. It never evaluates shell code,
 * scripts, reflection, or arbitrary expressions.
 */
object TerminalCommandDispatcher {
    fun execute(
        raw: String,
        state: TerminalUiState,
        onSelectInstrument: (String) -> Unit,
        onSelectTimeframe: (Timeframe) -> Unit,
        onManualTrade: (TradeDirection?) -> Unit,
        onEmergencyStop: () -> Unit,
        onReconcileOrders: () -> Unit,
        onToggleAutoTrade: (Boolean) -> Unit,
        emergencyStopped: Boolean
    ): String {
        val args = raw.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        if (args.isEmpty()) return "กรุณาระบุคำสั่ง พิมพ์ help เพื่อดูคำสั่งที่รองรับ"

        return when (args[0].lowercase()) {
            "help" -> HELP
            "status", "system" -> {
                if (args[0].equals("system", true) && args.getOrNull(1)?.equals("status", true) != true) {
                    return "รูปแบบคำสั่ง: system status"
                }
                "ACCOUNT=${state.accountMode} | CONNECTION=${state.connectionState} | VERIFIED=${state.sessionVerified}\n" +
                    "MARKET=${state.selectedInstrument} | TIMEFRAME=${state.selectedTimeframe.code} | " +
                    "ORDER_IN_FLIGHT=${state.isOrderInFlight} | UNRESOLVED=${state.unresolvedOrdersCount}\n" +
                    "REAL_TRADING=LOCKED"
            }
            "market" -> when (args.getOrNull(1)?.lowercase()) {
                "list" -> SUPPORTED_INSTRUMENTS.joinToString("\n") { it.symbol }
                "select" -> {
                    val requested = args.getOrNull(2) ?: return "รูปแบบคำสั่ง: market select EUR/USD"
                    val normalized = requested.replace("-", "/").replace("_", "/")
                    val match = SUPPORTED_INSTRUMENTS.firstOrNull {
                        it.symbol.equals(normalized, true) ||
                            it.symbol.replace("/", "").equals(requested.replace("/", ""), true)
                    } ?: return "ไม่รองรับสินทรัพย์: $requested"
                    onSelectInstrument(match.symbol)
                    "เลือกตลาด ${match.symbol} แล้ว"
                }
                else -> "รูปแบบคำสั่ง: market list | market select EUR/USD"
            }
            "timeframe", "tf" -> {
                val requested = args.getOrNull(1) ?: return "รูปแบบคำสั่ง: timeframe M1|M5|M15"
                val timeframe = Timeframe.entries.firstOrNull {
                    it.name.equals(requested, true) || it.code.equals(requested, true)
                } ?: return "ไม่รองรับ Timeframe: $requested (รองรับ M1, M5, M15)"
                onSelectTimeframe(timeframe)
                "ตั้ง Timeframe เป็น ${timeframe.name} (${timeframe.code})"
            }
            "trade" -> {
                if (args.size !in 2..3) return "รูปแบบคำสั่ง: trade buy [EUR/USD] | trade sell [EUR/USD]"
                val direction = when (args[1].lowercase()) {
                    "buy", "call" -> TradeDirection.CALL
                    "sell", "put" -> TradeDirection.PUT
                    else -> return "ทิศทางไม่ถูกต้อง ใช้ buy หรือ sell"
                }
                if (state.accountMode == "PRACTICE" && !state.sessionVerified) {
                    return "BLOCKED: Practice session ยังไม่ผ่านการยืนยัน"
                }
                if (state.accountMode == "PRACTICE") {
                    return "BLOCKED: Native IQ Option connector เป็น READ ONLY ในรุ่นนี้ — ยืนยัน Session/อ่าน Balance ได้ แต่ยังส่งคำสั่งซื้อขายไม่ได้"
                }
                if (state.accountMode !in setOf("PRACTICE", "SIMULATION") || !state.realAccountLocked) {
                    return "BLOCKED: REAL trading ถูกล็อกใน Terminal"
                }
                if (state.isOrderInFlight) return "BLOCKED: มีคำสั่งซื้อขายกำลังดำเนินการ"
                if (args.size == 3) {
                    val requested = args[2]
                    val match = SUPPORTED_INSTRUMENTS.firstOrNull {
                        it.symbol.equals(requested.replace("-", "/"), true) ||
                            it.symbol.replace("/", "").equals(requested.replace("/", ""), true)
                    } ?: return "ไม่รองรับสินทรัพย์: $requested"
                    if (match.symbol != state.selectedInstrument) {
                        return "BLOCKED: ตลาดที่ระบุ (" + match.symbol +
                            ") ยังไม่ใช่ตลาดที่ Active — ใช้ market select " + match.symbol +
                            " ก่อน แล้วจึงส่งคำสั่งอีกครั้ง"
                    }
                }
                onManualTrade(direction)
                "ส่งคำสั่ง ${direction.name} เข้าสู่เส้นทาง Order Coordinator แล้ว ตรวจสอบ Order Lifecycle เพื่อยืนยันผล"
            }
            "risk" -> when (args.getOrNull(1)?.lowercase()) {
                "status" -> "EMERGENCY_STOP=$emergencyStopped | ACCOUNT=${state.accountMode} | REAL=LOCKED"
                "stop" -> {
                    onEmergencyStop()
                    "ส่งคำสั่ง Emergency Stop แล้ว"
                }
                else -> "รูปแบบคำสั่ง: risk status | risk stop"
            }
            "orders" -> when (args.getOrNull(1)?.lowercase()) {
                "reconcile" -> {
                    onReconcileOrders()
                    "เริ่มตรวจสอบและ reconcile orders"
                }
                "list" -> "OPEN/PENDING/UNKNOWN: ${state.unresolvedOrdersCount} รายการค้าง — เปิด Order Lifecycle panel เพื่อตรวจรายละเอียด"
                else -> "รูปแบบคำสั่ง: orders list | orders reconcile"
            }
            "auto" -> when (args.getOrNull(1)?.lowercase()) {
                "on" -> {
                    if (state.accountMode !in setOf("PRACTICE", "SIMULATION") || !state.realAccountLocked) return "BLOCKED: REAL trading ถูกล็อก"
                    if (state.accountMode == "PRACTICE" && !state.sessionVerified) return "BLOCKED: Practice session ยังไม่ผ่านการยืนยัน"
                    if (state.accountMode == "PRACTICE") return "BLOCKED: Auto Trading PRACTICE ยังเปิดไม่ได้ เพราะ Native Broker connector เป็น READ ONLY"
                    onToggleAutoTrade(true)
                    "เปิด Auto Trading request แล้ว (ต้องผ่าน Risk Engine)"
                }
                "off" -> {
                    onToggleAutoTrade(false)
                    "ปิด Auto Trading request แล้ว"
                }
                else -> "รูปแบบคำสั่ง: auto on | auto off"
            }
            "clear" -> "CLEAR"
            else -> "ไม่รู้จักคำสั่ง: ${args[0]} — พิมพ์ help"
        }
    }

    const val HELP = """IQ TRADING AI COMMAND TERMINAL
help                         แสดงคำสั่ง
status | system status       สถานะระบบและบัญชี
market list                  รายการสินทรัพย์ที่รองรับ
market select EUR/USD        เลือกสินทรัพย์
timeframe M1|M5|M15          เปลี่ยน Timeframe
trade buy [EUR/USD]          ส่งคำสั่ง CALL (SIMULATION เท่านั้น)
trade sell [EUR/USD]         ส่งคำสั่ง PUT (SIMULATION เท่านั้น)
auto on | auto off           เปิด/ปิด Auto Trading
risk status | risk stop      ตรวจสอบ / Emergency Stop
orders list                  จำนวน Orders ที่ยังไม่คลี่คลาย
orders reconcile             ตรวจสอบสถานะ Orders
clear                        ล้างหน้าจอ Terminal

ข้อจำกัด: PRACTICE connector เป็น READ ONLY; ไม่รองรับ shell/script/exec และ REAL account
"""
}
