package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.local.TerminalLogEntry
import com.example.data.local.TerminalLogLevel
import com.example.ui.theme.LocalTradingColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun TerminalLogPanel(
    logs: List<TerminalLogEntry>,
    minimumLevel: TerminalLogLevel,
    notificationsEnabled: Boolean,
    onMinimumLevelChange: (TerminalLogLevel) -> Unit,
    onNotificationsChange: (Boolean) -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalTradingColors.current
    var query by remember { mutableStateOf("") }
    var selectedFilter by remember { mutableStateOf<TerminalLogLevel?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    val visible = logs.filter { entry ->
        entry.level.rank >= minimumLevel.rank &&
            (selectedFilter == null || entry.level == selectedFilter || entry.level == TerminalLogLevel.CRITICAL) &&
            (query.isBlank() || entry.message.contains(query, true) ||
                entry.category.contains(query, true) || entry.details.orEmpty().contains(query, true))
    }.take(100)

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("ล้าง Terminal Log ทั้งหมด?") },
            text = { Text("ประวัติที่บันทึกในเครื่องสำหรับบัญชีนี้จะถูกลบ ไม่สามารถย้อนคืนได้") },
            confirmButton = {
                TextButton(onClick = { confirmClear = false; onClear() }) { Text("ล้างประวัติ") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("ยกเลิก") } }
        )
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = colors.surfaceElevated,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, colors.cardBorder)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("TERMINAL LOG", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("${logs.size} records • Local SQLite • เก็บสูงสุด 1,000 รายการ",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton(onClick = { confirmClear = true }, enabled = logs.isNotEmpty()) { Text("ล้าง") }
            }

            Text("ระดับขั้นต่ำที่ต้องการแสดง", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                TerminalLogLevel.entries.forEach { level ->
                    FilterChip(
                        selected = minimumLevel == level,
                        onClick = { onMinimumLevelChange(level) },
                        label = { Text(level.label, style = MaterialTheme.typography.labelSmall) }
                    )
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("การแจ้งเตือน Android", style = MaterialTheme.typography.bodyMedium)
                    Text("ควบคุมการแจ้งเตือนทั่วไปจากระบบ Log",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = notificationsEnabled, onCheckedChange = onNotificationsChange)
            }

            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("ค้นหาเหตุการณ์ / ข้อความ / รายละเอียด") }
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                FilterChip(selected = selectedFilter == null, onClick = { selectedFilter = null }, label = { Text("ทั้งหมด") })
                listOf(TerminalLogLevel.WARNING, TerminalLogLevel.ERROR, TerminalLogLevel.CRITICAL).forEach { level ->
                    FilterChip(selected = selectedFilter == level, onClick = {
                        selectedFilter = if (selectedFilter == level) null else level
                    }, label = { Text(level.label, style = MaterialTheme.typography.labelSmall) })
                }
            }

            if (visible.isEmpty()) {
                Text("ไม่มี Log ที่ตรงกับตัวกรอง", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 12.dp))
            } else {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    visible.take(20).forEach { entry ->
                        val tint = when (entry.level) {
                            TerminalLogLevel.DEBUG -> MaterialTheme.colorScheme.onSurfaceVariant
                            TerminalLogLevel.INFO -> colors.cyan
                            TerminalLogLevel.WARNING -> colors.warning
                            TerminalLogLevel.ERROR, TerminalLogLevel.CRITICAL -> colors.bearish
                        }
                        Surface(color = colors.surfaceCanvas, shape = RoundedCornerShape(9.dp)) {
                            Column(modifier = Modifier.fillMaxWidth().padding(9.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("${entry.level.label} • ${entry.category}", color = tint,
                                        style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                                    Text(SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(Date(entry.timestampMillis)),
                                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Text(entry.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
                                if (!entry.details.isNullOrBlank()) {
                                    Text(entry.details, style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
