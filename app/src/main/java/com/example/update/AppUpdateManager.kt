package com.example.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.io.BufferedInputStream
import java.util.concurrent.TimeUnit

data class AppUpdateInfo(
    val versionCode: Long,
    val versionName: String,
    val apkUrl: String,
    val sha256: String,
    val minSupportedVersionCode: Long,
    val releaseNotes: String,
    val channel: String
)

sealed interface UpdateCheckResult {
    data class Available(val info: AppUpdateInfo) : UpdateCheckResult
    data object UpToDate : UpdateCheckResult
    data class Failed(val message: String) : UpdateCheckResult
}

class AppUpdateManager(private val context: Context) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .callTimeout(60, TimeUnit.SECONDS)
        .build()

    companion object {
        // Stable releases only. Beta builds must use a separately reviewed manifest.
        const val MANIFEST_URL =
            "https://github.com/watcharapongpuangjamp-del/IQ_TRADING_AI21/releases/latest/download/update.json"
    }

    suspend fun checkForUpdate(): UpdateCheckResult = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url(MANIFEST_URL)
                .header("Accept", "application/json")
                .header("Cache-Control", "no-cache")
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext UpdateCheckResult.Failed("GitHub ตอบกลับ HTTP ${response.code}")
                }
                val body = response.body?.string()
                    ?: return@withContext UpdateCheckResult.Failed("ไม่พบข้อมูล Update Manifest")
                val json = JSONObject(body)
                val info = AppUpdateInfo(
                    versionCode = json.getLong("versionCode"),
                    versionName = json.getString("versionName"),
                    apkUrl = json.getString("apkUrl"),
                    sha256 = json.getString("sha256").lowercase(),
                    minSupportedVersionCode = json.optLong("minSupportedVersionCode", 1L),
                    releaseNotes = json.optString("releaseNotes", "มีการปรับปรุงประสิทธิภาพและแก้ไขข้อผิดพลาด"),
                    channel = json.optString("channel", "stable")
                )
                require(info.versionCode > 0) { "versionCode ไม่ถูกต้อง" }
                require(info.minSupportedVersionCode > 0) { "minSupportedVersionCode ไม่ถูกต้อง" }
                val apkUri = Uri.parse(info.apkUrl)
                require(
                    apkUri.scheme == "https" &&
                        apkUri.host == "github.com" &&
                        apkUri.path.orEmpty().startsWith(
                            "/watcharapongpuangjamp-del/IQ_TRADING_AI21/releases/download/"
                        )
                ) { "แหล่ง APK ไม่ใช่ Stable Release ของ Repository ที่กำหนด" }
                require(info.channel == "stable") { "ยอมรับเฉพาะ Stable Release เท่านั้น" }
                require(info.sha256.matches(Regex("[a-f0-9]{64}"))) { "SHA-256 ไม่ถูกต้อง" }
                val currentVersion = currentVersionCode()
                if (info.versionCode <= currentVersion) {
                    UpdateCheckResult.UpToDate
                } else if (currentVersion < info.minSupportedVersionCode) {
                    UpdateCheckResult.Failed(
                        "แอปเวอร์ชันนี้เก่าเกินไปสำหรับการอัปเดตอัตโนมัติ ต้องติดตั้งรุ่นรองรับก่อน"
                    )
                } else {
                    UpdateCheckResult.Available(info)
                }
            }
        } catch (error: Exception) {
            UpdateCheckResult.Failed(error.message ?: "ตรวจสอบอัปเดตไม่สำเร็จ")
        }
    }

    suspend fun downloadAndVerify(info: AppUpdateInfo): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder().url(info.apkUrl).build()
            client.newCall(request).execute().use { response ->
                check(response.isSuccessful) { "ดาวน์โหลด APK ไม่สำเร็จ: HTTP ${response.code}" }
                val body = requireNotNull(response.body) { "ไม่พบไฟล์ APK" }
                val directory = File(context.cacheDir, "updates").apply { mkdirs() }
                val apk = File(directory, "iq-trading-ai-${info.versionCode}.apk")
                val partial = File(directory, "${apk.name}.part")
                check(body.contentLength() <= 0L || body.contentLength() <= 200L * 1024L * 1024L) {
                    "ไฟล์ APK ใหญ่เกินขนาดที่อนุญาต"
                }
                val digest = MessageDigest.getInstance("SHA-256")
                var totalBytes = 0L
                BufferedInputStream(body.byteStream()).use { input ->
                    partial.outputStream().buffered().use { output ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            totalBytes += count
                            check(totalBytes <= 200L * 1024L * 1024L) {
                                "ไฟล์ APK ใหญ่เกินขนาดที่อนุญาต"
                            }
                            digest.update(buffer, 0, count)
                            output.write(buffer, 0, count)
                        }
                    }
                }
                val actualSha256 = digest.digest().joinToString("") { "%02x".format(it) }
                check(actualSha256.equals(info.sha256, ignoreCase = true)) {
                    partial.delete()
                    "SHA-256 ไม่ตรงกับ Manifest ยกเลิกการติดตั้ง"
                }
                check(partial.renameTo(apk)) {
                    partial.delete()
                    "ไม่สามารถบันทึกไฟล์ APK ที่ตรวจสอบแล้ว"
                }
                apk
            }
        }
    }

    fun canRequestPackageInstalls(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()

    fun installPermissionSettingsIntent(): Intent? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            )
        } else {
            null
        }

    fun install(apk: File) {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apk
        )
        val intent = Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
            data = uri
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    private fun currentVersionCode(): Long {
        val packageInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageInfo(context.packageName,
                android.content.pm.PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0)
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            packageInfo.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            packageInfo.versionCode.toLong()
        }
    }
}
