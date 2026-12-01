package com.example.ui.components

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Icon
import com.example.update.AppUpdateInfo
import com.example.update.AppUpdateManager
import com.example.update.UpdateCheckResult
import kotlinx.coroutines.launch
import java.io.File

@Composable
fun AppUpdateCard() {
    val context = LocalContext.current
    val manager = remember(context) { AppUpdateManager(context.applicationContext) }
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var downloading by remember { mutableStateOf(false) }
    var installing by remember { mutableStateOf(false) }
    var updateInfo by remember { mutableStateOf<AppUpdateInfo?>(null) }
    var pendingInstallApk by remember { mutableStateOf<File?>(null) }
    var status by remember { mutableStateOf("กำลังตรวจสอบ GitHub Stable Release...") }
    val busy = checking || downloading || installing

    fun launchVerifiedInstaller(apk: File) {
        try {
            manager.install(apk)
            status = "ส่งไฟล์ที่ตรวจสอบแล้วไปยัง Android Package Installer — กรุณายืนยันการติดตั้ง"
        } catch (error: Exception) {
            installing = false
            status = "เปิดตัวติดตั้งไม่สำเร็จ: ${error.localizedMessage ?: "Unknown error"}"
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        val apk = pendingInstallApk
        if (apk == null || !apk.exists()) {
            installing = false
            status = "ไม่พบไฟล์อัปเดตที่ตรวจสอบแล้ว กรุณากด UPDATE NOW อีกครั้ง"
        } else if (manager.canRequestPackageInstalls()) {
            launchVerifiedInstaller(apk)
        } else {
            installing = false
            status = "ยังไม่ได้อนุญาตให้ IQ Trading AI ติดตั้งอัปเดตจากแหล่งนี้"
        }
    }

    suspend fun runOneTapUpdate() {
        if (busy) return
        checking = true
        updateInfo = null
        pendingInstallApk = null
        status = "กำลังตรวจสอบเวอร์ชันล่าสุดจาก GitHub Stable Release..."
        try {
            when (val check = manager.checkForUpdate()) {
                UpdateCheckResult.UpToDate -> {
                    status = "แอปเป็นเวอร์ชันล่าสุดแล้ว"
                }
                is UpdateCheckResult.Failed -> {
                    status = "ตรวจสอบอัปเดตไม่สำเร็จ: ${check.message}"
                }
                is UpdateCheckResult.Available -> {
                    updateInfo = check.info
                    checking = false
                    downloading = true
                    status = "พบ ${check.info.versionName} (Build ${check.info.versionCode}) กำลังดาวน์โหลดและตรวจ SHA-256..."
                    val download = manager.downloadAndVerify(check.info)
                    download.onSuccess { apk ->
                        pendingInstallApk = apk
                        downloading = false
                        installing = true
                        status = "ตรวจสอบ SHA-256 ผ่านแล้ว กำลังเตรียมติดตั้ง..."
                        if (manager.canRequestPackageInstalls()) {
                            launchVerifiedInstaller(apk)
                        } else {
                            val permissionIntent = manager.installPermissionSettingsIntent()
                            if (permissionIntent == null) {
                                installing = false
                                status = "Android ไม่สามารถเปิดหน้าการอนุญาตติดตั้งได้"
                            } else {
                                status = "อนุญาตให้ IQ Trading AI ติดตั้งแอปจากแหล่งนี้ แล้วระบบจะเปิดตัวติดตั้งให้อัตโนมัติ"
                                permissionLauncher.launch(permissionIntent)
                            }
                        }
                    }.onFailure { error ->
                        downloading = false
                        status = "ดาวน์โหลดหรือ SHA-256 Verification ไม่ผ่าน: ${error.localizedMessage ?: "Unknown error"}"
                    }
                }
            }
        } catch (error: Exception) {
            status = "อัปเดตไม่สำเร็จ: ${error.localizedMessage ?: "Unknown error"}"
        } finally {
            checking = false
            downloading = false
        }
    }

    LaunchedEffect(Unit) {
        checking = true
        when (val result = manager.checkForUpdate()) {
            is UpdateCheckResult.Available -> {
                updateInfo = result.info
                status = "พบเวอร์ชันใหม่ ${result.info.versionName} — พร้อมอัปเดต"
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
                Text(
                    "Application Update Center",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }
            Text(
                "ตรวจสอบ GitHub Stable Release ดาวน์โหลด APK และตรวจ SHA-256 อัตโนมัติ โดยไม่แตะต้องฐานข้อมูล SQLite",
                style = MaterialTheme.typography.bodySmall
            )
            updateInfo?.let { info ->
                Text(
                    "เวอร์ชันใหม่: ${info.versionName} (Build ${info.versionCode})",
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold
                )
                Text("ช่องทาง: ${info.channel}", style = MaterialTheme.typography.labelSmall)
                Text(info.releaseNotes, style = MaterialTheme.typography.bodySmall)
            }
            Text(
                status,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button(
                onClick = { scope.launch { runOneTapUpdate() } },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().testTag("update_now_button")
            ) {
                if (busy) {
                    CircularProgressIndicator(strokeWidth = 2.dp)
                    Text(
                        when {
                            checking -> "กำลังตรวจสอบ..."
                            downloading -> "กำลังดาวน์โหลดและตรวจสอบ..."
                            else -> "กำลังเตรียมติดตั้ง..."
                        }
                    )
                } else {
                    Text("UPDATE NOW")
                }
            }
            Text(
                "ระบบจะเรียก Android Package Installer หลังตรวจสอบ SHA-256 ผ่าน Android อาจขออนุญาตติดตั้งครั้งแรกและต้องให้ผู้ใช้ยืนยัน การอัปเดตต้องใช้ลายเซ็นเดียวกับแอปเดิม",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
