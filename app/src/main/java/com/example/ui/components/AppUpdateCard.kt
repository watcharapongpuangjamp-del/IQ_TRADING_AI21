package com.example.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.compose.material3.Icon
import com.example.update.AppUpdateInfo
import com.example.update.AppUpdateManager
import com.example.update.UpdateCheckResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun AppUpdateCard() {
    val context = LocalContext.current
    val manager = remember(context) { AppUpdateManager(context.applicationContext) }
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var downloading by remember { mutableStateOf(false) }
    var updateInfo by remember { mutableStateOf<AppUpdateInfo?>(null) }
    var verifiedApk by remember { mutableStateOf<File?>(null) }
    var status by remember { mutableStateOf("กดตรวจสอบเพื่อค้นหาเวอร์ชันล่าสุดจาก GitHub Stable Release") }

    LaunchedEffect(Unit) {
        checking = true
        when (val result = manager.checkForUpdate()) {
            is UpdateCheckResult.Available -> {
                updateInfo = result.info
                status = "พบเวอร์ชันใหม่จาก GitHub Stable Release"
            }
            UpdateCheckResult.UpToDate -> status = "แอปเป็นเวอร์ชันล่าสุดแล้ว"
            is UpdateCheckResult.Failed -> status = "ตรวจสอบอัตโนมัติไม่สำเร็จ: ${result.message}"
        }
        checking = false
    }

    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(16.dp),
        tonalElevation = 2.dp,
        modifier = Modifier.fillMaxWidth().testTag("app_update_center_card")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Rounded.SystemUpdate, contentDescription = null)
                Text("Application Update Center", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            }
            Text("เวอร์ชันปัจจุบันจะถูกเปรียบเทียบกับ GitHub Stable Release โดยไม่แตะต้องฐานข้อมูล SQLite", style = MaterialTheme.typography.bodySmall)
            updateInfo?.let { info ->
                Text("พบเวอร์ชันใหม่: ${info.versionName} (Build ${info.versionCode})", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                Text("ช่องทาง: ${info.channel}", style = MaterialTheme.typography.labelSmall)
                Text(info.releaseNotes, style = MaterialTheme.typography.bodySmall)
                if (verifiedApk != null) {
                    Text("ดาวน์โหลดและตรวจสอบ SHA-256 เรียบร้อยแล้ว", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
                }
            }
            Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            checking = true
                            status = "กำลังตรวจสอบ GitHub Release..."
                            updateInfo = null
                            verifiedApk = null
                            when (val result = manager.checkForUpdate()) {
                                is UpdateCheckResult.Available -> {
                                    updateInfo = result.info
                                    status = "พร้อมดาวน์โหลดและตรวจสอบไฟล์อัปเดต"
                                }
                                UpdateCheckResult.UpToDate -> status = "แอปเป็นเวอร์ชันล่าสุดแล้ว"
                                is UpdateCheckResult.Failed -> status = "ตรวจสอบไม่สำเร็จ: ${result.message}"
                            }
                            checking = false
                        }
                    },
                    enabled = !checking && !downloading,
                    modifier = Modifier.weight(1f).testTag("check_app_update_button")
                ) {
                    if (checking) CircularProgressIndicator(strokeWidth = 2.dp)
                    else Text("ตรวจสอบอัปเดต")
                }
                Button(
                    onClick = {
                        val info = updateInfo ?: return@Button
                        scope.launch {
                            downloading = true
                            status = "กำลังดาวน์โหลด APK..."
                            val result = manager.downloadAndVerify(info)
                            result.onSuccess {
                                verifiedApk = it
                                status = "ตรวจสอบไฟล์ผ่าน พร้อมติดตั้ง"
                            }.onFailure {
                                verifiedApk = null
                                status = "ดาวน์โหลดไม่สำเร็จ: ${it.message}"
                            }
                            downloading = false
                        }
                    },
                    enabled = updateInfo != null && !checking && !downloading && verifiedApk == null,
                    modifier = Modifier.weight(1f).testTag("download_app_update_button")
                ) {
                    if (downloading) CircularProgressIndicator(strokeWidth = 2.dp)
                    else {
                        Icon(Icons.Rounded.CloudDownload, contentDescription = null)
                        Text("ดาวน์โหลด")
                    }
                }
            }
            verifiedApk?.let { apk ->
                Button(
                    onClick = {
                        if (manager.canRequestPackageInstalls()) {
                            manager.install(apk)
                        } else {
                            status = "อนุญาตให้ติดตั้งแอปจากแหล่งนี้ในหน้าการตั้งค่า Android ก่อน"
                            manager.openInstallPermissionSettings()
                        }
                    },
                    modifier = Modifier.fillMaxWidth().testTag("install_app_update_button")
                ) {
                    Text("ติดตั้งอัปเดต")
                }
            }
            Text(
                "การติดตั้งจะใช้ Android Package Installer และต้องยืนยันจากผู้ใช้ แอปเดิมต้องใช้ลายเซ็นเดียวกับ APK ใหม่",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
