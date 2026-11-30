package com.example.data.remote

import com.example.model.Candle
import com.example.model.SUPPORTED_INSTRUMENTS
import com.example.security.SecretRedactor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

data class PracticeBalanceInfo(
    val balanceId: Long,
    val amount: Double,
    val currency: String
)

data class IqOptionOrderAck(
    val brokerOrderId: String,
    val entryPrice: Double,
    val expiresAtSec: Long,
    val optionTypeId: Int,
    val activeId: Int,
    val rejectedReason: String? = null
) {
    val accepted: Boolean
        get() = rejectedReason == null && brokerOrderId.isNotBlank()
}

data class IqOptionSettlement(
    val optionId: String,
    val won: Boolean,
    val isDraw: Boolean,
    val pnl: Double,
    val entryPrice: Double,
    val exitPrice: Double
)

sealed interface IqOptionAuthOutcome {
    data class Success(
        val ssid: String,
        val sessionId: String,
        val balanceInfo: PracticeBalanceInfo,
        val emailMasked: String,
        val latencyMs: Double
    ) : IqOptionAuthOutcome

    data class RequiresTwoFactor(
        val twoFactorToken: String,
        val method: String,
        val detail: String
    ) : IqOptionAuthOutcome

    data class Error(
        val message: String
    ) : IqOptionAuthOutcome
}

sealed interface AuthParseResult {
    data class Success(val ssid: String) : AuthParseResult
    data class RequiresTwoFactor(val token: String, val method: String, val detail: String) : AuthParseResult
    data class Failure(val message: String) : AuthParseResult
}

/**
 * Pure protocol codec & parser for IQ Option HTTP v2 Auth and WebSocket trading frames.
 * Strictly enforces Practice (`type == 4`) account isolation.
 */
object IqOptionProtocolCodec {
    const val DEFAULT_LOGIN_URL = "https://auth.iqoption.com/api/v2/login"
    const val DEFAULT_VERIFY_2FA_URL = "https://auth.iqoption.com/api/v2/verify/2fa"
    const val DEFAULT_WS_URL = "wss://iqoption.com/echo/websocket"

    val PRIMARY_ACTIVE_IDS: Map<String, Int> = mapOf(
        "EUR/USD" to 1,
        "GBP/USD" to 5,
        "USD/JPY" to 6,
        "BTC/USD" to 816,
        "XAU/USD" to 74
    )

    val OTC_ACTIVE_IDS: Map<String, Int> = mapOf(
        "EUR/USD" to 76,
        "GBP/USD" to 77,
        "USD/JPY" to 79,
        "BTC/USD" to 816,
        "XAU/USD" to 829
    )

    fun candidateActiveIds(instrument: String, cachedActiveId: Int? = null): List<Int> {
        val list = mutableListOf<Int>()
        if (cachedActiveId != null && cachedActiveId > 0) list.add(cachedActiveId)
        PRIMARY_ACTIVE_IDS[instrument]?.let { if (it !in list) list.add(it) }
        OTC_ACTIVE_IDS[instrument]?.let { if (it !in list) list.add(it) }
        if (list.isEmpty()) list.add(1)
        return list
    }

    fun buildLoginPayload(email: String, password: String): String =
        JSONObject()
            .put("identifier", email.trim())
            .put("password", password)
            .toString()

    fun buildVerify2faPayload(token: String, otpCode: String): String =
        JSONObject()
            .put("token", token.trim())
            .put("code", otpCode.trim())
            .toString()

    fun parseAuthResponse(
        statusCode: Int,
        rawBody: String,
        setCookieHeaders: List<String> = emptyList(),
        secretsToRedact: Array<String?> = emptyArray()
    ): AuthParseResult {
        val json = runCatching { JSONObject(rawBody) }.getOrNull()
        val dataObj = json?.optJSONObject("data")
        val codeStr = json?.optString("code", "").orEmpty().lowercase()

        var ssid = dataObj?.optString("ssid", "").orEmpty().ifBlank {
            json?.optString("ssid", "").orEmpty()
        }.trim()

        if (ssid.isBlank()) {
            for (cookieLine in setCookieHeaders) {
                for (part in cookieLine.split(";")) {
                    val trimmed = part.trim()
                    if (trimmed.startsWith("ssid=", ignoreCase = true)) {
                        val candidate = trimmed.substringAfter("=").trim()
                        if (candidate.isNotBlank()) {
                            ssid = candidate
                            break
                        }
                    }
                }
                if (ssid.isNotBlank()) break
            }
        }

        if (ssid.isNotBlank() && statusCode < 400) {
            return AuthParseResult.Success(ssid)
        }

        val twoFactorToken = dataObj?.optString("token", "").orEmpty().ifBlank {
            json?.optString("token", "").orEmpty()
        }.trim()
        val requires2fa = codeStr in setOf("verify", "verify_required", "two_factor") ||
            (twoFactorToken.isNotBlank() && ssid.isBlank())

        if (requires2fa && twoFactorToken.isNotBlank()) {
            val method = dataObj?.optString("method", "sms").orEmpty().ifBlank { "sms" }
            return AuthParseResult.RequiresTwoFactor(
                token = twoFactorToken,
                method = method,
                detail = "กรุณากรอกรหัสยืนยัน 2FA (${method.uppercase()}) จาก IQ Option"
            )
        }

        val errMsg = dataObj?.optString("message", "")?.takeIf { it.isNotBlank() }
            ?: json?.optString("message", "")?.takeIf { it.isNotBlank() }
            ?: if (statusCode in 401..403) "อีเมลหรือรหัสผ่าน IQ Option ไม่ถูกต้อง"
            else "IQ Option login failed (HTTP $statusCode)"

        val safeMsg = SecretRedactor.redact(errMsg, *secretsToRedact)
        return AuthParseResult.Failure(safeMsg)
    }

    /**
     * Strictly selects ONLY IQ Option PRACTICE balance (`type == 4`).
     * Never selects REAL money (`type == 1`). Returns null if no Practice balance exists.
     */
    fun selectPracticeBalance(balancesArray: JSONArray?): PracticeBalanceInfo? {
        if (balancesArray == null) return null
        for (i in 0 until balancesArray.length()) {
            val item = balancesArray.optJSONObject(i) ?: continue
            if (item.optInt("type", -1) == 4) {
                val id = item.optLong("id", -1L)
                if (id <= 0L) continue
                val amount = (item.optDouble("amount", 0.0) * 100.0).roundToLong() / 100.0
                val currency = item.optString("currency", "USD").ifBlank { "USD" }.uppercase()
                return PracticeBalanceInfo(balanceId = id, amount = amount, currency = currency)
            }
        }
        return null
    }

    /**
     * Computes IQ Option minute-aligned expiration Unix timestamp and option_type_id.
     * - `3` = Turbo options (<= 5 min)
     * - `1` = Binary options (> 5 min)
     * Advances by an extra minute if < 30s remain in the current minute.
     */
    fun computeExpirationTimestamp(nowEpochSec: Long, expirySeconds: Int): Pair<Long, Int> {
        val minutes = max(1, (expirySeconds + 59) / 60)
        val optionTypeId = if (minutes <= 5) 3 else 1
        val currentMinute = nowEpochSec - (nowEpochSec % 60L)
        val secondsLeft = 60L - (nowEpochSec % 60L)
        val baseMinute = currentMinute + if (secondsLeft < 30L) 120L else 60L
        val expired = baseMinute + (minutes - 1) * 60L
        return expired to optionTypeId
    }

    fun buildOpenOptionBody(
        practiceBalanceId: Long,
        activeId: Int,
        optionTypeId: Int,
        direction: String,
        expiredEpochSec: Long,
        amount: Double,
        profitPercent: Int
    ): JSONObject {
        val roundedAmount = (amount * 100.0).roundToLong() / 100.0
        return JSONObject()
            .put("user_balance_id", practiceBalanceId)
            .put("active_id", activeId)
            .put("option_type_id", optionTypeId)
            .put("direction", direction.lowercase())
            .put("expired", expiredEpochSec)
            .put("price", roundedAmount)
            .put("profit_percent", profitPercent)
    }

    fun normalizeCandleJson(raw: JSONObject?): Candle? {
        if (raw == null) return null
        val tsRaw = raw.optLong("from", 0L).takeIf { it > 0L }
            ?: raw.optLong("timestamp", 0L)
        if (tsRaw <= 0L) return null
        val tsMs = if (tsRaw > 10_000_000_000L) tsRaw else tsRaw * 1000L
        val openP = raw.optDouble("open", 0.0)
        val closeP = raw.optDouble("close", 0.0)
        if (openP <= 0.0 || closeP <= 0.0 || openP.isNaN() || closeP.isNaN()) return null
        val rawHigh = raw.optDouble("max", raw.optDouble("high", max(openP, closeP)))
        val rawLow = raw.optDouble("min", raw.optDouble("low", min(openP, closeP)))
        val volume = max(0.0, raw.optDouble("volume", 0.0))
        return Candle(
            timestampMillis = tsMs,
            open = openP,
            high = max(rawHigh, max(openP, closeP)),
            low = min(rawLow, min(openP, closeP)),
            close = closeP,
            volume = volume
        )
    }

    fun parseCandlesArray(candlesArray: JSONArray?): List<Candle> {
        if (candlesArray == null) return emptyList()
        val parsed = mutableListOf<Candle>()
        for (i in 0 until candlesArray.length()) {
            normalizeCandleJson(candlesArray.optJSONObject(i))?.let { parsed.add(it) }
        }
        return parsed.sortedBy { it.timestampMillis }
    }

    fun parseCandleGeneratedTick(msg: JSONObject?): Triple<Int, Int, Candle>? {
        if (msg == null) return null
        val activeId = msg.optInt("active_id", 0)
        val size = msg.optInt("size", 60)
        if (activeId <= 0) return null
        val candle = normalizeCandleJson(msg) ?: return null
        return Triple(activeId, size, candle)
    }

    fun parseOpenOptionResponse(
        frame: JSONObject,
        expiredEpochSec: Long,
        optionTypeId: Int,
        activeId: Int,
        fallbackEntryPrice: Double
    ): IqOptionOrderAck {
        val statusCode = frame.optInt("status", 0)
        val msg = frame.optJSONObject("msg")
        val optionId = msg?.opt("id")?.toString()?.takeIf { it.isNotBlank() && it != "null" }
            ?: msg?.opt("option_id")?.toString()?.takeIf { it.isNotBlank() && it != "null" }

        if ((statusCode >= 4000) || optionId == null) {
            val detail = msg?.optString("message", "")?.takeIf { it.isNotBlank() }
                ?: msg?.optString("reason", "")?.takeIf { it.isNotBlank() }
                ?: frame.opt("msg")?.toString()?.takeIf { it.isNotBlank() && it != "null" }
                ?: "IQ Option ปฏิเสธคำสั่ง Practice (status=$statusCode)"
            return IqOptionOrderAck(
                brokerOrderId = "",
                entryPrice = fallbackEntryPrice,
                expiresAtSec = expiredEpochSec,
                optionTypeId = optionTypeId,
                activeId = activeId,
                rejectedReason = detail
            )
        }

        val entryPrice = msg.optDouble("value", Double.NaN).takeIf { !it.isNaN() && it > 0.0 }
            ?: msg.optDouble("price_open", Double.NaN).takeIf { !it.isNaN() && it > 0.0 }
            ?: fallbackEntryPrice

        return IqOptionOrderAck(
            brokerOrderId = optionId,
            entryPrice = entryPrice,
            expiresAtSec = expiredEpochSec,
            optionTypeId = optionTypeId,
            activeId = activeId,
            rejectedReason = null
        )
    }

    fun parseOptionSettlement(
        msg: JSONObject,
        fallbackStake: Double,
        fallbackEntryPrice: Double
    ): IqOptionSettlement? {
        val resultObj = msg.optJSONObject("result") ?: msg
        val winStr = resultObj.optString("win", "").lowercase()
        val isClosed = resultObj.optBoolean("is_closed", false)
        if (!isClosed && winStr !in setOf("win", "loose", "loss", "equal")) {
            return null
        }

        val optId = resultObj.opt("id")?.toString()?.takeIf { it.isNotBlank() && it != "null" }
            ?: resultObj.opt("option_id")?.toString()?.takeIf { it.isNotBlank() && it != "null" }
            ?: return null

        val invested = resultObj.optDouble("amount", Double.NaN)
            .takeIf { !it.isNaN() && it > 0.0 } ?: fallbackStake
        val winAmount = resultObj.optDouble("win_amount", 0.0).takeIf { !it.isNaN() } ?: 0.0
        val entryP = resultObj.optDouble("value", Double.NaN)
            .takeIf { !it.isNaN() && it > 0.0 } ?: fallbackEntryPrice
        val exitP = resultObj.optDouble("close_value", Double.NaN)
            .takeIf { !it.isNaN() && it > 0.0 }
            ?: resultObj.optDouble("exp_value", Double.NaN).takeIf { !it.isNaN() && it > 0.0 }
            ?: entryP

        val won = winStr == "win"
        val isDraw = winStr == "equal"
        val rawPnl = when {
            won -> if (winAmount > 0.0) winAmount - invested else invested * 0.85
            isDraw -> 0.0
            else -> -invested
        }
        val roundedPnl = (rawPnl * 100.0).roundToLong() / 100.0

        return IqOptionSettlement(
            optionId = optId,
            won = won || isDraw,
            isDraw = isDraw,
            pnl = roundedPnl,
            entryPrice = entryP,
            exitPrice = exitP
        )
    }

    fun maskEmail(email: String): String {
        val clean = email.trim()
        val at = clean.indexOf('@')
        if (at <= 0) return "practice@local"
        val local = clean.substring(0, at)
        val domain = clean.substring(at + 1)
        return if (local.length <= 2) "${local.first()}***@$domain" else "${local.take(2)}***@$domain"
    }
}

/**
 * Direct on-phone IQ Option Practice connector over HTTPS v2 + WSS (`wss://iqoption.com/echo/websocket`).
 * Strictly restricted to IQ Option's PRACTICE (`type == 4`) account balance.
 */
class IqOptionDirectClient(
    private val loginUrl: String = IqOptionProtocolCodec.DEFAULT_LOGIN_URL,
    private val verify2faUrl: String = IqOptionProtocolCodec.DEFAULT_VERIFY_2FA_URL,
    private val wsUrl: String = IqOptionProtocolCodec.DEFAULT_WS_URL,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(12, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()
) {
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val pendingRequests = ConcurrentHashMap<String, CompletableDeferred<JSONObject>>()
    private val closedOptions = ConcurrentHashMap<String, JSONObject>()
    private val activeIdCache = ConcurrentHashMap<String, Int>()

    @Volatile
    private var webSocket: WebSocket? = null

    @Volatile
    private var tickListener: ((Int, Int, Candle) -> Unit)? = null

    @Volatile
    private var disconnectListener: ((String) -> Unit)? = null

    @Volatile
    var isConnected: Boolean = false
        private set

    @Volatile
    var currentSsid: String = ""
        private set

    @Volatile
    var practiceBalanceId: Long? = null
        private set

    @Volatile
    var currentPracticeBalance: Double = 0.0
        private set

    @Volatile
    var currentCurrency: String = "USD"
        private set

    @Volatile
    var currentSessionId: String = ""
        private set

    suspend fun signInAndConnect(
        email: String,
        password: String,
        otpCode: String = "",
        twoFactorToken: String = ""
    ): IqOptionAuthOutcome = withContext(Dispatchers.IO) {
        val startedNs = System.nanoTime()
        val cleanEmail = email.trim()
        val cleanOtp = otpCode.trim()
        val cleanTfToken = twoFactorToken.trim()

        if (cleanEmail.isBlank() || !cleanEmail.contains("@")) {
            return@withContext IqOptionAuthOutcome.Error("กรุณากรอกอีเมลบัญชี IQ Option ที่ถูกต้อง")
        }
        if (password.isBlank() && (cleanTfToken.isBlank() || cleanOtp.isBlank())) {
            return@withContext IqOptionAuthOutcome.Error("กรุณากรอกรหัสผ่านบัญชี IQ Option")
        }

        disconnect()

        val authResult = try {
            if (cleanTfToken.isNotBlank() && cleanOtp.isNotBlank()) {
                postAuthJson(verify2faUrl, IqOptionProtocolCodec.buildVerify2faPayload(cleanTfToken, cleanOtp), password, cleanOtp)
            } else {
                val first = postAuthJson(loginUrl, IqOptionProtocolCodec.buildLoginPayload(cleanEmail, password), password, cleanOtp)
                if (first is AuthParseResult.RequiresTwoFactor && cleanOtp.isNotBlank()) {
                    postAuthJson(verify2faUrl, IqOptionProtocolCodec.buildVerify2faPayload(first.token, cleanOtp), password, cleanOtp)
                } else {
                    first
                }
            }
        } catch (e: Exception) {
            val safeErr = SecretRedactor.redact(e.localizedMessage, password, cleanOtp, cleanTfToken)
                .ifBlank { "ไม่สามารถติดต่อ auth.iqoption.com ได้" }
            return@withContext IqOptionAuthOutcome.Error("เชื่อมต่อ IQ Option Auth ไม่สำเร็จ: $safeErr")
        }

        when (authResult) {
            is AuthParseResult.RequiresTwoFactor -> {
                return@withContext IqOptionAuthOutcome.RequiresTwoFactor(
                    twoFactorToken = authResult.token,
                    method = authResult.method,
                    detail = authResult.detail
                )
            }
            is AuthParseResult.Failure -> {
                return@withContext IqOptionAuthOutcome.Error(authResult.message)
            }
            is AuthParseResult.Success -> {
                return@withContext completeWebSocketHandshake(
                    ssid = authResult.ssid,
                    email = cleanEmail,
                    startedNs = startedNs
                )
            }
        }
    }

    suspend fun reconnectWithSavedCredentials(
        savedSsid: String?,
        email: String,
        savedPassword: String?
    ): IqOptionAuthOutcome = withContext(Dispatchers.IO) {
        val startedNs = System.nanoTime()
        if (!savedSsid.isNullOrBlank()) {
            disconnect()
            val wsRes = completeWebSocketHandshake(savedSsid.trim(), email.trim(), startedNs)
            if (wsRes is IqOptionAuthOutcome.Success) {
                return@withContext wsRes
            }
        }
        if (!savedPassword.isNullOrBlank() && email.isNotBlank()) {
            return@withContext signInAndConnect(email = email, password = savedPassword)
        }
        IqOptionAuthOutcome.Error("เซสชัน IQ Option หมดอายุ กรุณาลงชื่อเข้าใช้อีกครั้ง")
    }

    private suspend fun completeWebSocketHandshake(
        ssid: String,
        email: String,
        startedNs: Long
    ): IqOptionAuthOutcome {
        return try {
            openWebSocket()
            val ssidResp = sendWsRaw(
                name = "ssid",
                msg = ssid,
                requestId = "ssid_${UUID.randomUUID().toString().take(8)}",
                timeoutMs = 12_000L
            )
            if (ssidResp.opt("msg") == false) {
                disconnect()
                return IqOptionAuthOutcome.Error("IQ Option WebSocket ปฏิเสธ session token (ssid)")
            }

            val balInfo = fetchPracticeBalanceInternal()
                ?: run {
                    disconnect()
                    return IqOptionAuthOutcome.Error("ไม่พบยอดบัญชี Practice (type=4) ในบัญชี IQ Option นี้ — ปฏิเสธการใช้บัญชีจริง")
                }

            currentSsid = ssid
            practiceBalanceId = balInfo.balanceId
            currentPracticeBalance = balInfo.amount
            currentCurrency = balInfo.currency
            currentSessionId = "iq_mob_${UUID.randomUUID().toString().take(10)}"
            isConnected = true

            val latencyMs = ((System.nanoTime() - startedNs) / 1_000_000.0).coerceAtLeast(1.0)
            IqOptionAuthOutcome.Success(
                ssid = ssid,
                sessionId = currentSessionId,
                balanceInfo = balInfo,
                emailMasked = IqOptionProtocolCodec.maskEmail(email),
                latencyMs = latencyMs
            )
        } catch (e: Exception) {
            disconnect()
            val safeErr = SecretRedactor.redact(e.localizedMessage, ssid)
                .ifBlank { "WebSocket handshake failed" }
            IqOptionAuthOutcome.Error("เชื่อมต่อ IQ Option WebSocket ไม่สำเร็จ: $safeErr")
        }
    }

    private fun postAuthJson(
        url: String,
        jsonBody: String,
        vararg secrets: String?
    ): AuthParseResult {
        val req = Request.Builder()
            .url(url)
            .post(jsonBody.toRequestBody(jsonMediaType))
            .addHeader("Accept", "application/json")
            .addHeader("Content-Type", "application/json")
            .addHeader("User-Agent", "Mozilla/5.0")
            .build()

        httpClient.newCall(req).execute().use { resp ->
            val rawBody = resp.body?.string().orEmpty()
            val cookies = resp.headers("Set-Cookie")
            return IqOptionProtocolCodec.parseAuthResponse(
                statusCode = resp.code,
                rawBody = rawBody,
                setCookieHeaders = cookies,
                secretsToRedact = arrayOf(*secrets)
            )
        }
    }

    private suspend fun openWebSocket() {
        val openSignal = CompletableDeferred<Unit>()
        val req = Request.Builder()
            .url(wsUrl)
            .addHeader("Origin", "https://iqoption.com")
            .addHeader("User-Agent", "Mozilla/5.0")
            .build()

        val ws = httpClient.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                openSignal.complete(Unit)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleIncomingFrame(text)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val safeMsg = SecretRedactor.redact(t.localizedMessage, currentSsid)
                    .ifBlank { "IQ Option WebSocket connection lost" }
                if (!openSignal.isCompleted) {
                    openSignal.completeExceptionally(IllegalStateException(safeMsg))
                }
                isConnected = false
                failPendingRequests(safeMsg)
                disconnectListener?.invoke(safeMsg)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                isConnected = false
                val msg = if (code != 1000) "IQ Option WebSocket closed ($code)" else ""
                if (msg.isNotEmpty()) {
                    failPendingRequests(msg)
                    disconnectListener?.invoke(msg)
                }
            }
        })
        webSocket = ws
        withTimeout(12_000L) {
            openSignal.await()
        }
    }

    private fun handleIncomingFrame(rawText: String) {
        val frame = runCatching { JSONObject(rawText) }.getOrNull() ?: return
        val reqId = frame.optString("request_id", "").trim()
        if (reqId.isNotEmpty()) {
            pendingRequests.remove(reqId)?.complete(frame)
        }

        val name = frame.optString("name", "")
        when (name) {
            "profile" -> {
                val msg = frame.optJSONObject("msg") ?: return
                val balances = msg.optJSONArray("balances") ?: return
                IqOptionProtocolCodec.selectPracticeBalance(balances)?.let { info ->
                    practiceBalanceId = info.balanceId
                    currentPracticeBalance = info.amount
                    currentCurrency = info.currency
                }
            }
            "socket-option-closed", "option-closed" -> {
                val msg = frame.optJSONObject("msg") ?: return
                val optId = msg.opt("id")?.toString()?.takeIf { it.isNotBlank() && it != "null" }
                    ?: msg.opt("option_id")?.toString()?.takeIf { it.isNotBlank() && it != "null" }
                if (optId != null) {
                    closedOptions[optId] = msg
                }
            }
            "candle-generated" -> {
                val msg = frame.optJSONObject("msg") ?: return
                val parsed = IqOptionProtocolCodec.parseCandleGeneratedTick(msg) ?: return
                tickListener?.invoke(parsed.first, parsed.second, parsed.third)
            }
        }
    }

    private fun failPendingRequests(reason: String) {
        val ex = IllegalStateException(reason)
        pendingRequests.values.forEach { it.completeExceptionally(ex) }
        pendingRequests.clear()
    }

    private suspend fun sendWsRaw(
        name: String,
        msg: Any,
        requestId: String = "req_${UUID.randomUUID().toString().take(10)}",
        timeoutMs: Long = 12_000L
    ): JSONObject = withContext(Dispatchers.IO) {
        val ws = webSocket ?: throw IllegalStateException("IQ Option WebSocket is not connected.")
        val deferred = CompletableDeferred<JSONObject>()
        pendingRequests[requestId] = deferred
        val payload = JSONObject()
            .put("name", name)
            .put("request_id", requestId)
            .put("msg", msg)
            .toString()
        val sent = ws.send(payload)
        if (!sent) {
            pendingRequests.remove(requestId)
            throw IllegalStateException("ไม่สามารถส่งคำสั่งผ่าน IQ Option WebSocket ได้")
        }
        try {
            withTimeout(timeoutMs) {
                deferred.await()
            }
        } finally {
            pendingRequests.remove(requestId)
        }
    }

    private suspend fun sendMessage(
        msgName: String,
        body: JSONObject,
        version: String = "1.0",
        timeoutMs: Long = 12_000L
    ): JSONObject {
        val envelope = JSONObject()
            .put("name", msgName)
            .put("version", version)
            .put("body", body)
        return sendWsRaw("sendMessage", envelope, timeoutMs = timeoutMs)
    }

    private suspend fun fetchPracticeBalanceInternal(): PracticeBalanceInfo? {
        runCatching {
            val balBody = JSONObject()
                .put("types_ids", JSONArray().put(1).put(4))
                .put("tournaments_statuses_ids", JSONArray().put(3).put(2))
            val resp = sendMessage("internal-billing.get-balances", balBody, version = "1.0")
            val arr = resp.optJSONArray("msg")
            IqOptionProtocolCodec.selectPracticeBalance(arr)?.let { return it }
        }

        val profResp = sendMessage("core.get-profile", JSONObject(), version = "1.0")
        val msgObj = profResp.optJSONObject("msg")
        val resultObj = msgObj?.optJSONObject("result") ?: msgObj
        val arr = resultObj?.optJSONArray("balances")
        return IqOptionProtocolCodec.selectPracticeBalance(arr)
    }

    suspend fun refreshPracticeBalance(): Result<PracticeBalanceInfo> = runCatching {
        if (!isConnected) throw IllegalStateException("ยังไม่ได้เชื่อมต่อ IQ Option Practice")
        val info = fetchPracticeBalanceInternal()
            ?: throw IllegalStateException("ไม่พบบัญชี Practice (type=4)")
        practiceBalanceId = info.balanceId
        currentPracticeBalance = info.amount
        currentCurrency = info.currency
        info
    }

    suspend fun fetchCandles(
        instrument: String,
        timeframeSec: Int,
        count: Int = 120
    ): Result<List<Candle>> = runCatching {
        if (!isConnected) throw IllegalStateException("IQ Option Practice ยังไม่ได้เชื่อมต่อ")
        val nowSec = System.currentTimeMillis() / 1000L
        val candidates = IqOptionProtocolCodec.candidateActiveIds(instrument, activeIdCache[instrument])
        for (activeId in candidates) {
            val body = JSONObject()
                .put("active_id", activeId)
                .put("size", timeframeSec)
                .put("to", nowSec)
                .put("count", count.coerceIn(30, 300))
            val resp = sendMessage("get-candles", body, version = "2.0")
            val msgObj = resp.optJSONObject("msg")
            val parsed = IqOptionProtocolCodec.parseCandlesArray(msgObj?.optJSONArray("candles"))
            if (parsed.isNotEmpty()) {
                activeIdCache[instrument] = activeId
                return@runCatching parsed
            }
        }
        throw IllegalStateException("IQ Option ไม่ส่งข้อมูลแท่งเทียนสำหรับ $instrument")
    }

    fun subscribeLiveCandles(
        instrument: String,
        timeframeSec: Int,
        onCandle: (Candle) -> Unit,
        onDisconnected: (String) -> Unit
    ) {
        val activeId = activeIdCache[instrument] ?: IqOptionProtocolCodec.PRIMARY_ACTIVE_IDS[instrument] ?: 1
        tickListener = { incomingActiveId, incomingSize, candle ->
            if (incomingActiveId == activeId && incomingSize == timeframeSec) {
                onCandle(candle)
            }
        }
        disconnectListener = onDisconnected
        val ws = webSocket ?: return
        val subPayload = JSONObject()
            .put("name", "subscribeMessage")
            .put("request_id", "sub_${UUID.randomUUID().toString().take(8)}")
            .put(
                "msg",
                JSONObject()
                    .put("name", "candle-generated")
                    .put(
                        "params",
                        JSONObject().put(
                            "routingFilters",
                            JSONObject()
                                .put("active_id", activeId)
                                .put("size", timeframeSec)
                        )
                    )
            )
            .toString()
        ws.send(subPayload)
    }

    suspend fun placePracticeOption(
        instrument: String,
        direction: String,
        amount: Double,
        expirySeconds: Int,
        fallbackEntryPrice: Double
    ): Result<IqOptionOrderAck> = runCatching {
        val balId = practiceBalanceId
        if (!isConnected || balId == null || balId <= 0L) {
            throw IllegalStateException("บัญชี IQ Option Practice ยังไม่ได้เชื่อมต่อ")
        }

        val refreshed = refreshPracticeBalance().getOrNull()
        val usableBal = refreshed?.amount ?: currentPracticeBalance
        if (amount > usableBal) {
            throw IllegalArgumentException(
                "ยอด Practice คงเหลือ ($${String.format("%.2f", usableBal)}) ไม่พอสำหรับไม้ละ $${String.format("%.2f", amount)}"
            )
        }

        val activeId = activeIdCache[instrument]
            ?: IqOptionProtocolCodec.PRIMARY_ACTIVE_IDS[instrument]
            ?: 1
        val nowSec = System.currentTimeMillis() / 1000L
        val (expiredSec, optionTypeId) = IqOptionProtocolCodec.computeExpirationTimestamp(nowSec, expirySeconds)
        val spec = SUPPORTED_INSTRUMENTS.firstOrNull { it.symbol == instrument } ?: SUPPORTED_INSTRUMENTS.first()
        val profitPercent = (spec.payoutRate * 100.0).roundToInt()

        val body = IqOptionProtocolCodec.buildOpenOptionBody(
            practiceBalanceId = balId,
            activeId = activeId,
            optionTypeId = optionTypeId,
            direction = direction,
            expiredEpochSec = expiredSec,
            amount = amount,
            profitPercent = profitPercent
        )

        val resp = sendMessage("binary-options.open-option", body, version = "1.0")
        val ack = IqOptionProtocolCodec.parseOpenOptionResponse(
            frame = resp,
            expiredEpochSec = expiredSec,
            optionTypeId = optionTypeId,
            activeId = activeId,
            fallbackEntryPrice = fallbackEntryPrice
        )
        if (ack.accepted) {
            refreshPracticeBalance()
        }
        ack
    }

    suspend fun queryOptionResult(
        optionId: String,
        stake: Double,
        fallbackEntryPrice: Double
    ): Result<IqOptionSettlement?> = runCatching {
        closedOptions[optionId]?.let { cached ->
            IqOptionProtocolCodec.parseOptionSettlement(cached, stake, fallbackEntryPrice)?.let {
                refreshPracticeBalance()
                return@runCatching it
            }
        }
        if (!isConnected) return@runCatching null

        val numericId = optionId.toLongOrNull()
        val body = JSONObject().apply {
            if (numericId != null) put("option_id", numericId) else put("option_id", optionId)
        }
        val resp = sendMessage("binary-options.get-option", body, version = "1.0")
        val msgObj = resp.optJSONObject("msg") ?: return@runCatching null
        val settled = IqOptionProtocolCodec.parseOptionSettlement(msgObj, stake, fallbackEntryPrice)
        if (settled != null) {
            refreshPracticeBalance()
        }
        settled
    }

    fun disconnect() {
        isConnected = false
        currentSsid = ""
        practiceBalanceId = null
        currentSessionId = ""
        tickListener = null
        disconnectListener = null
        failPendingRequests("Disconnected")
        webSocket?.close(1000, "Practice session closed")
        webSocket = null
    }
}
