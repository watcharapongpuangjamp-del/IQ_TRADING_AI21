package com.example.data.remote

import com.example.model.Candle
import com.example.model.SUPPORTED_INSTRUMENTS
import com.example.model.TradingInvestmentMode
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
    val rejectedReason: String? = null,
    val activeLabel: String = "",
    val profitPercent: Int = 85,
    val isDigital: Boolean = false
) {
    val accepted: Boolean
        get() = rejectedReason == null && brokerOrderId.isNotBlank()
}

data class TradableActiveCandidate(
    val activeId: Int,
    val rawName: String,
    val normalizedTicker: String,
    val optionTypeId: Int,
    val isOtc: Boolean,
    val enabled: Boolean,
    val isSuspended: Boolean,
    val scheduleOpen: Boolean,
    val profitPercent: Int
) {
    val isTradableNow: Boolean
        get() = enabled && !isSuspended && scheduleOpen
}

data class InitializationSnapshot(
    val fetchedAtMs: Long,
    val candidates: List<TradableActiveCandidate>
)

data class DigitalInstrumentSelection(
    val activeId: Int,
    val instrumentId: String,
    val instrumentIndex: Long,
    val expirationSec: Long,
    val activeLabel: String
)

data class IqOptionSettlement(
    val optionId: String,
    val won: Boolean,
    val isDraw: Boolean,
    val pnl: Double,
    val entryPrice: Double,
    val exitPrice: Double,
    // Optional broker-returned metadata. Null means the broker response did not provide it.
    val brokerExpiryEpochSec: Long? = null,
    val brokerOptionTypeId: Int? = null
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
    const val BINARY_CONTRACT_EXPIRY_SECONDS = 900
    const val DEFAULT_LOGIN_URL = "https://auth.iqoption.com/api/v2/login"
    const val DEFAULT_VERIFY_2FA_URL = "https://auth.iqoption.com/api/v2/verify/2fa"
    const val DEFAULT_WS_URL = "wss://iqoption.com/echo/websocket"

    val PRIMARY_ACTIVE_IDS: Map<String, Int> = mapOf(
        "EUR/USD" to 1,
        "EUR/USD-OTC" to 76,
        "GBP/USD" to 5,
        "GBP/USD-OTC" to 77,
        "USD/JPY" to 6,
        "USD/JPY-OTC" to 79,
        "BTC/USD" to 816,
        "XAU/USD" to 74,
        "XAU/USD-OTC" to 829
    )

    val OTC_ACTIVE_IDS: Map<String, Int> = mapOf(
        "EUR/USD" to 76,
        "EUR/USD-OTC" to 76,
        "GBP/USD" to 77,
        "GBP/USD-OTC" to 77,
        "USD/JPY" to 79,
        "USD/JPY-OTC" to 79,
        "BTC/USD" to 816,
        "XAU/USD" to 829,
        "XAU/USD-OTC" to 829
    )

    fun normalizeTicker(rawName: String): String {
        var clean = rawName.trim().uppercase()
        for (prefix in listOf("FRONT.", "CRYPTO.", "FOREX.", "STOCKS.", "COMMODITIES.")) {
            if (clean.startsWith(prefix)) {
                clean = clean.removePrefix(prefix)
            }
        }
        return clean.replace("/", "").replace("_", "").replace(" ", "")
    }

    fun isExplicitOtcInstrument(instrument: String): Boolean =
        normalizeTicker(instrument).endsWith("-OTC")

    fun candidateActiveIds(instrument: String, cachedActiveId: Int? = null): List<Int> {
        val list = mutableListOf<Int>()
        if (cachedActiveId != null && cachedActiveId > 0) list.add(cachedActiveId)
        if (isExplicitOtcInstrument(instrument)) {
            OTC_ACTIVE_IDS[instrument]?.let { if (it !in list) list.add(it) }
        } else {
            PRIMARY_ACTIVE_IDS[instrument]?.let { if (it !in list) list.add(it) }
            OTC_ACTIVE_IDS[instrument]?.let { if (it !in list) list.add(it) }
        }
        if (list.isEmpty()) list.add(1)
        return list
    }

    fun isWithinSchedule(scheduleArray: JSONArray?, nowEpochSec: Long): Boolean {
        if (scheduleArray == null || scheduleArray.length() == 0) return true
        for (i in 0 until scheduleArray.length()) {
            var openSec = -1L
            var closeSec = -1L
            val pairArr = scheduleArray.optJSONArray(i)
            if (pairArr != null && pairArr.length() >= 2) {
                openSec = pairArr.optLong(0, -1L)
                closeSec = pairArr.optLong(1, -1L)
            } else {
                val obj = scheduleArray.optJSONObject(i)
                if (obj != null) {
                    openSec = obj.optLong("open", -1L)
                    closeSec = obj.optLong("close", -1L)
                }
            }
            if (openSec > 10_000_000_000L) openSec /= 1000L
            if (closeSec > 10_000_000_000L) closeSec /= 1000L
            if (openSec > 0L && closeSec > openSec && nowEpochSec in openSec until closeSec) {
                return true
            }
        }
        return false
    }

    fun parseInitializationData(msgObj: JSONObject?, nowEpochSec: Long): InitializationSnapshot? {
        if (msgObj == null) return null
        val collected = mutableListOf<TradableActiveCandidate>()

        fun parseBucket(bucketName: String, optionTypeId: Int) {
            val bucket = msgObj.optJSONObject(bucketName) ?: return
            val activesObj = bucket.optJSONObject("actives")
            if (activesObj != null) {
                val keys = activesObj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val item = activesObj.optJSONObject(key) ?: continue
                    extractActiveCandidate(item, key.toIntOrNull(), optionTypeId, nowEpochSec)?.let {
                        collected.add(it)
                    }
                }
            } else {
                val activesArr = bucket.optJSONArray("actives") ?: return
                for (i in 0 until activesArr.length()) {
                    val item = activesArr.optJSONObject(i) ?: continue
                    extractActiveCandidate(item, null, optionTypeId, nowEpochSec)?.let {
                        collected.add(it)
                    }
                }
            }
        }

        parseBucket("turbo", 3)
        parseBucket("binary", 1)
        if (collected.isEmpty()) return null
        return InitializationSnapshot(
            fetchedAtMs = System.currentTimeMillis(),
            candidates = collected
        )
    }

    private fun extractActiveCandidate(
        item: JSONObject,
        fallbackId: Int?,
        optionTypeId: Int,
        nowEpochSec: Long
    ): TradableActiveCandidate? {
        val activeId = item.optInt("id", fallbackId ?: -1)
        if (activeId <= 0) return null
        val rawName = item.optString("name", "").trim()
        val normalized = normalizeTicker(rawName)
        if (normalized.isBlank()) return null
        val enabled = item.optBoolean("enabled", true)
        val isSuspended = item.optBoolean("is_suspended", false)
        val scheduleOpen = isWithinSchedule(item.optJSONArray("schedule"), nowEpochSec)
        val commission = item.optJSONObject("option")
            ?.optJSONObject("profit")
            ?.optDouble("commission", Double.NaN)
        val profitPercent = if (commission != null && !commission.isNaN() && commission in 0.0..75.0) {
            (100.0 - commission).roundToInt().coerceIn(25, 99)
        } else {
            85
        }
        val isOtc = normalized.endsWith("-OTC")
        return TradableActiveCandidate(
            activeId = activeId,
            rawName = rawName,
            normalizedTicker = normalized,
            optionTypeId = optionTypeId,
            isOtc = isOtc,
            enabled = enabled,
            isSuspended = isSuspended,
            scheduleOpen = scheduleOpen,
            profitPercent = profitPercent
        )
    }

    fun optionTypeIdsForMode(mode: TradingInvestmentMode): List<Int> = when (mode) {
        TradingInvestmentMode.BLITZ -> listOf(3) // Turbo only
        TradingInvestmentMode.BINARY -> listOf(1) // Binary only
        TradingInvestmentMode.DIGITAL, TradingInvestmentMode.FUTURE -> emptyList()
    }

    /**
     * Phase C1 is Binary-only. Chart timeframe is an analysis setting and must
     * never be reused as the broker contract expiry. The current verified
     * Binary route requests the broker's 15-minute expiry slot.
     */
    /**
     * Expiry capability matrix verified for the current Phase C1 executor.
     *
     * Classic Binary currently exposes only the verified 15-minute contract slot.
     * Turbo durations (1-5m) are intentionally not enabled here: they require the
     * separate BLITZ/Turbo executor and settlement path, not just a shorter number.
     */
    fun supportedDurationsForMode(mode: TradingInvestmentMode): List<Int> = when (mode) {
        TradingInvestmentMode.BINARY -> listOf(BINARY_CONTRACT_EXPIRY_SECONDS)
        TradingInvestmentMode.BLITZ,
        TradingInvestmentMode.DIGITAL,
        TradingInvestmentMode.FUTURE -> emptyList()
    }

    /**
     * Selects a broker-supported contract duration independently from chart TF.
     * Phase C1 currently has one verified Binary duration, so dynamic selection
     * safely resolves to 900s until additional broker contract capabilities pass tests.
     */
    fun selectDurationSeconds(
        mode: TradingInvestmentMode,
        preferredDurationSeconds: Int,
        confidenceScore: Int,
        marketRegime: String
    ): Int {
        val supported = supportedDurationsForMode(mode)
        require(supported.isNotEmpty()) {
            "ยังไม่มี Duration Executor ที่ยืนยันแล้วสำหรับ ${mode.name}"
        }
        require(confidenceScore in 0..100) { "confidenceScore ต้องอยู่ระหว่าง 0-100" }
        require(preferredDurationSeconds in supported) {
            "Duration ที่ตั้งไว้ ${preferredDurationSeconds}s ยังไม่รองรับสำหรับ ${mode.name}; Broker-verified: ${supported.joinToString()}s"
        }
        return preferredDurationSeconds
    }

    fun requestedExpirySecondsForMode(
        mode: TradingInvestmentMode,
        selectedExpirySeconds: Int
    ): Int {
        val supported = supportedDurationsForMode(mode)
        require(selectedExpirySeconds in supported) {
            "Duration ${selectedExpirySeconds}s ไม่อยู่ในรายการที่ยืนยันแล้วสำหรับ ${mode.name}: ${supported.joinToString()}s"
        }
        return selectedExpirySeconds
    }

    fun resolveTradableTargets(
        instrument: String,
        expirySeconds: Int,
        initSnapshot: InitializationSnapshot?,
        cachedActiveId: Int? = null,
        fallbackProfitPercent: Int = 85,
        allowedOptionTypeIds: List<Int>? = null,
        allowStaticFallback: Boolean = true
    ): List<TradableActiveCandidate> {
        val optionTypes = allowedOptionTypeIds?.distinct().orEmpty().ifEmpty {
            if (allowedOptionTypeIds != null) emptyList()
            else {
                val preferredType = if (expirySeconds <= 300) 3 else 1
                listOf(preferredType, if (preferredType == 3) 1 else 3)
            }
        }
        val baseTicker = normalizeTicker(instrument)
        val explicitOtc = baseTicker.endsWith("-OTC")
        val rootTicker = baseTicker.removeSuffix("-OTC")
        val otcTicker = "$rootTicker-OTC"

        val ordered = mutableListOf<TradableActiveCandidate>()
        val seenKeys = HashSet<Pair<Int, Int>>()

        fun addCandidate(c: TradableActiveCandidate) {
            val key = c.activeId to c.optionTypeId
            if (seenKeys.add(key)) ordered.add(c)
        }

        if (initSnapshot != null) {
            val openMatches = initSnapshot.candidates.filter { it.isTradableNow }
            for (optionType in optionTypes) {
                if (explicitOtc) {
                    openMatches.filter { it.normalizedTicker == otcTicker && it.optionTypeId == optionType }.forEach(::addCandidate)
                } else {
                    openMatches.filter { it.normalizedTicker == rootTicker && it.optionTypeId == optionType }.forEach(::addCandidate)
                    openMatches.filter { it.normalizedTicker == otcTicker && it.optionTypeId == optionType }.forEach(::addCandidate)
                }
            }
        }

        if (ordered.isEmpty() && allowStaticFallback && optionTypes.isNotEmpty()) {
            val fallbackIds = candidateActiveIds(instrument, cachedActiveId)
            for (optType in optionTypes) {
                for (aid in fallbackIds) {
                    val isOtc = OTC_ACTIVE_IDS[instrument] == aid && PRIMARY_ACTIVE_IDS[instrument] != aid
                    addCandidate(
                        TradableActiveCandidate(
                            activeId = aid,
                            rawName = if (isOtc) otcTicker else rootTicker,
                            normalizedTicker = if (isOtc) otcTicker else rootTicker,
                            optionTypeId = optType,
                            isOtc = isOtc,
                            enabled = true,
                            isSuspended = false,
                            scheduleOpen = true,
                            profitPercent = fallbackProfitPercent
                        )
                    )
                }
            }
        }
        return ordered
    }

    fun summarizeOpenSupportedPairs(initSnapshot: InitializationSnapshot?): List<String> {
        if (initSnapshot == null) return emptyList()
        val openTickers = initSnapshot.candidates.filter { it.isTradableNow }.map { it.normalizedTicker }.toSet()
        return SUPPORTED_INSTRUMENTS.mapNotNull { spec ->
            val t = normalizeTicker(spec.symbol)
            when {
                t in openTickers -> spec.symbol
                !t.endsWith("-OTC") && "$t-OTC" in openTickers -> "${spec.symbol} (OTC)"
                else -> null
            }
        }.distinct()
    }

    fun isRetryableAvailabilityError(reason: String?): Boolean {
        val lower = reason.orEmpty().lowercase()
        return lower.contains("not available") ||
            lower.contains("cannot purchase") ||
            lower.contains("suspended") ||
            lower.contains("closed") ||
            lower.contains("expired") ||
            lower.contains("disabled") ||
            lower.contains("active") ||
            lower.contains("commission") ||
            lower.contains("profit")
    }

    fun selectDigitalInstrument(
        instrumentsArray: JSONArray?,
        activeId: Int,
        activeLabel: String,
        direction: String,
        periodSec: Int,
        spotPrice: Double,
        nowEpochSec: Long
    ): DigitalInstrumentSelection? {
        if (instrumentsArray == null || instrumentsArray.length() == 0) return null
        val dirLower = direction.trim().lowercase()
        val buckets = mutableListOf<Triple<Long, Long, JSONObject>>()
        for (i in 0 until instrumentsArray.length()) {
            val item = instrumentsArray.optJSONObject(i) ?: continue
            var exp = item.optLong("expiration", 0L)
            if (exp > 10_000_000_000L) exp /= 1000L
            val deadtime = item.optLong("deadtime", 30L).coerceAtLeast(10L)
            if (exp <= nowEpochSec + deadtime) continue
            val period = item.optLong("period", 60L)
            val periodPenalty = kotlin.math.abs(period - periodSec.toLong())
            buckets.add(Triple(periodPenalty, exp, item))
        }
        if (buckets.isEmpty()) return null
        val sortedBuckets = buckets.sortedWith(compareBy<Triple<Long, Long, JSONObject>> { it.first }.thenBy { it.second })

        for ((_, exp, bucket) in sortedBuckets) {
            val dataArr = bucket.optJSONArray("data") ?: continue
            var sptMatch: DigitalInstrumentSelection? = null
            var nearestMatch: DigitalInstrumentSelection? = null
            var bestStrikeDiff = Double.MAX_VALUE

            for (j in 0 until dataArr.length()) {
                val entry = dataArr.optJSONObject(j) ?: continue
                val entryDir = entry.optString("direction", "").lowercase()
                if (entryDir.isNotEmpty() && entryDir != dirLower) continue
                val symbol = entry.optString("symbol", "")
                    .ifBlank { entry.optString("instrument_id", "") }
                    .trim()
                if (symbol.isBlank()) continue
                val idx = entry.optLong("instrument_index", bucket.optLong("index", 0L))
                val candidate = DigitalInstrumentSelection(
                    activeId = activeId,
                    instrumentId = symbol,
                    instrumentIndex = idx,
                    expirationSec = exp,
                    activeLabel = activeLabel
                )
                if (symbol.endsWith("SPT", ignoreCase = true)) {
                    sptMatch = candidate
                    break
                }
                val strike = entry.optString("strike", "").toDoubleOrNull()
                    ?: entry.optDouble("strike", Double.NaN).takeIf { !it.isNaN() }
                if (strike != null && spotPrice > 0.0) {
                    val diff = kotlin.math.abs(strike - spotPrice)
                    if (diff < bestStrikeDiff) {
                        bestStrikeDiff = diff
                        nearestMatch = candidate
                    }
                } else if (nearestMatch == null) {
                    nearestMatch = candidate
                }
            }
            if (sptMatch != null) return sptMatch
            if (nearestMatch != null) return nearestMatch
        }
        return null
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
     * Computes IQ Option's aligned expiration Unix timestamp and option_type_id.
     * - `3` = Turbo options (<= 5 min): minute-aligned with 30s purchase cutoff.
     * - `1` = Binary options (> 5 min): 15-minute (900s) slot-aligned with >= 300s buffer.
     *
     * For Binary, expirySeconds selects the contract interval/slot, not a promise
     * that the position closes exactly expirySeconds after the fill. The broker
     * aligns the contract to an eligible 15-minute boundary, so actual holding
     * time can be longer. Callers must schedule settlement from this returned
     * epoch and expose the computed remaining duration to risk/UI.
     */
    fun computeExpirationTimestamp(nowEpochSec: Long, expirySeconds: Int): Pair<Long, Int> {
        val minutes = max(1, (expirySeconds + 59) / 60)
        val optionTypeId = if (minutes <= 5) 3 else 1
        if (optionTypeId == 3) {
            val currentMinute = nowEpochSec - (nowEpochSec % 60L)
            val secondsLeft = 60L - (nowEpochSec % 60L)
            val baseMinute = currentMinute + if (secondsLeft < 30L) 120L else 60L
            val expired = baseMinute + (minutes - 1) * 60L
            return expired to optionTypeId
        }
        val slotStep = 900L
        var binaryExpired = ((nowEpochSec / slotStep) + 1L) * slotStep
        val minLeadSec = max(300L, minutes * 60L - 120L)
        while ((binaryExpired - nowEpochSec) < minLeadSec) {
            binaryExpired += slotStep
        }
        return binaryExpired to optionTypeId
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
        val winStr = resultObj.optString("win", "").trim().lowercase()
        val isClosed = resultObj.optBoolean("is_closed", false)
        // A terminal win label alone is not sufficient: require explicit broker
        // closure and a recognized outcome before recording any settlement.
        if (!isClosed || winStr !in setOf("win", "loose", "loss", "equal")) {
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
        // A winning result without broker-returned payout is not enough to
        // calculate realized PnL. Keep it unresolved instead of assuming a
        // fixed payout percentage that may differ by asset or contract.
        if (won && winAmount <= 0.0) return null
        val rawPnl = when {
            won -> winAmount - invested
            isDraw -> 0.0
            else -> -invested
        }
        val roundedPnl = (rawPnl * 100.0).roundToLong() / 100.0
        // These fields are optional and are treated as broker-confirmed only when
        // explicitly present in the settlement payload. Never substitute the
        // locally requested expiry or option type here.
        val brokerExpiryEpochSec = resultObj.optLong("expired", 0L)
            .takeIf { it > 0L }
        val brokerOptionTypeId = resultObj.optInt("option_type_id", 0)
            .takeIf { it > 0 }

        return IqOptionSettlement(
            optionId = optId,
            won = won || isDraw,
            isDraw = isDraw,
            pnl = roundedPnl,
            entryPrice = entryP,
            exitPrice = exitP,
            brokerExpiryEpochSec = brokerExpiryEpochSec,
            brokerOptionTypeId = brokerOptionTypeId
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
    private val closedPositions = ConcurrentHashMap<String, JSONObject>()
    private val activeIdCache = ConcurrentHashMap<String, Int>()
    private val activeLabelCache = ConcurrentHashMap<String, String>()
    private val digitalOrderMap = ConcurrentHashMap<String, Double>()

    @Volatile
    private var initSnapshot: InitializationSnapshot? = null

    @Volatile
    private var serverClockOffsetMs: Long = 0L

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

    fun serverNowEpochSec(): Long =
        ((System.currentTimeMillis() + serverClockOffsetMs) / 1000L).coerceAtLeast(1L)

    fun resolvedActiveId(instrument: String): Int =
        activeIdCache[instrument] ?: IqOptionProtocolCodec.PRIMARY_ACTIVE_IDS[instrument] ?: 1

    fun resolvedActiveLabel(instrument: String): String =
        activeLabelCache[instrument] ?: instrument

    fun openSupportedInstrumentsHint(): List<String> =
        IqOptionProtocolCodec.summarizeOpenSupportedPairs(initSnapshot)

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

            // Preload market initialization schedule & payouts best-effort
            runCatching { ensureInitializationData(force = true) }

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
            "timeSync" -> {
                val rawTime = frame.optLong("msg", 0L)
                if (rawTime > 0L) {
                    val serverMs = if (rawTime > 10_000_000_000L) rawTime else rawTime * 1000L
                    serverClockOffsetMs = serverMs - System.currentTimeMillis()
                }
            }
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
            "position-changed" -> {
                val msg = frame.optJSONObject("msg") ?: return
                if (msg.optString("status", "").equals("closed", ignoreCase = true)) {
                    msg.opt("id")?.toString()?.takeIf { it.isNotBlank() && it != "null" }?.let { pid ->
                        closedPositions[pid] = msg
                    }
                    msg.opt("external_id")?.toString()?.takeIf { it.isNotBlank() && it != "null" }?.let { eid ->
                        closedPositions[eid] = msg
                    }
                    val orderIds = msg.optJSONObject("raw_event")?.optJSONArray("order_ids")
                    if (orderIds != null) {
                        for (i in 0 until orderIds.length()) {
                            val oid = orderIds.opt(i)?.toString()
                            if (!oid.isNullOrBlank()) {
                                closedPositions[oid] = msg
                            }
                        }
                    }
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

    private suspend fun ensureInitializationData(force: Boolean = false): InitializationSnapshot? {
        val current = initSnapshot
        val nowMs = System.currentTimeMillis()
        if (!force && current != null && (nowMs - current.fetchedAtMs) < 45_000L) {
            return current
        }
        for (ver in listOf("3.0", "1.0")) {
            val resp = runCatching {
                sendMessage("get-initialization-data", JSONObject(), version = ver, timeoutMs = 12_000L)
            }.getOrNull() ?: continue
            val parsed = IqOptionProtocolCodec.parseInitializationData(resp.optJSONObject("msg"), serverNowEpochSec())
            if (parsed != null) {
                initSnapshot = parsed
                return parsed
            }
        }
        return current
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
        val initSnap = runCatching { ensureInitializationData(force = false) }.getOrNull()
        val nowSec = serverNowEpochSec()

        val preferredTargets = IqOptionProtocolCodec.resolveTradableTargets(
            instrument = instrument,
            expirySeconds = timeframeSec,
            initSnapshot = initSnap,
            cachedActiveId = activeIdCache[instrument]
        )
        val orderedIds = mutableListOf<Pair<Int, String>>()
        val seen = HashSet<Int>()
        for (target in preferredTargets) {
            if (seen.add(target.activeId)) {
                val label = if (target.isOtc && !IqOptionProtocolCodec.isExplicitOtcInstrument(instrument)) {
                    "$instrument (OTC #${target.activeId})"
                } else {
                    instrument
                }
                orderedIds.add(target.activeId to label)
            }
        }
        for (aid in IqOptionProtocolCodec.candidateActiveIds(instrument, activeIdCache[instrument])) {
            if (seen.add(aid)) {
                val isOtcFallback = IqOptionProtocolCodec.OTC_ACTIVE_IDS[instrument] == aid &&
                    IqOptionProtocolCodec.PRIMARY_ACTIVE_IDS[instrument] != aid
                orderedIds.add(aid to if (isOtcFallback) "$instrument (OTC #$aid)" else instrument)
            }
        }

        for ((activeId, label) in orderedIds) {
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
                activeLabelCache[instrument] = label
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
        fallbackEntryPrice: Double,
        investmentMode: TradingInvestmentMode = TradingInvestmentMode.BINARY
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

        if (investmentMode == TradingInvestmentMode.FUTURE) {
            throw UnsupportedOperationException(
                "โหมด FX / CFD / Futures ยังไม่มี Executor และ Settlement Protocol ที่ยืนยันแล้ว จึงปิดการส่งคำสั่งไว้"
            )
        }

        val requestedExpirySeconds = IqOptionProtocolCodec.requestedExpirySecondsForMode(
            mode = investmentMode,
            selectedExpirySeconds = expirySeconds
        )

        if (investmentMode == TradingInvestmentMode.DIGITAL) {
            val digitalAck = tryPlaceDigitalOption(
                balId = balId,
                instrument = instrument,
                direction = direction,
                amount = amount,
                expirySeconds = requestedExpirySeconds,
                fallbackEntryPrice = fallbackEntryPrice
            )
            if (digitalAck == null || !digitalAck.accepted) {
                throw IllegalStateException(
                    digitalAck?.rejectedReason ?: "ไม่พบ Digital instrument ที่เปิดซื้อขายได้สำหรับ $instrument"
                )
            }
            activeIdCache[instrument] = digitalAck.activeId
            activeLabelCache[instrument] = digitalAck.activeLabel
            refreshPracticeBalance()
            return@runCatching digitalAck
        }

        val spec = SUPPORTED_INSTRUMENTS.firstOrNull { it.symbol == instrument } ?: SUPPORTED_INSTRUMENTS.first()
        val defaultProfit = (spec.payoutRate * 100.0).roundToInt()
        val allowedOptionTypes = IqOptionProtocolCodec.optionTypeIdsForMode(investmentMode)
        require(allowedOptionTypes.isNotEmpty()) { "ไม่พบ Option Type ที่รองรับสำหรับ ${investmentMode.labelTh}" }

        // Trading requires a current broker initialization snapshot. Never place orders using guessed static IDs.
        var snap = runCatching { ensureInitializationData(force = true) }.getOrNull()
            ?: throw IllegalStateException("ไม่สามารถยืนยันรายการสินทรัพย์และประเภท Option จาก IQ Option ได้ จึงงดส่งคำสั่ง")
        val triedKeys = HashSet<Pair<Int, Int>>()
        var targets = IqOptionProtocolCodec.resolveTradableTargets(
            instrument = instrument,
            expirySeconds = requestedExpirySeconds,
            initSnapshot = snap,
            cachedActiveId = activeIdCache[instrument],
            fallbackProfitPercent = defaultProfit,
            allowedOptionTypeIds = allowedOptionTypes,
            allowStaticFallback = false
        )
        if (targets.isEmpty()) {
            throw IllegalStateException(
                "ไม่พบ $instrument ที่เปิดซื้อขายในประเภท ${investmentMode.labelTh} จากข้อมูลตลาดล่าสุด"
            )
        }

        var lastRejectedAck: IqOptionOrderAck? = null
        var refreshedOnce = false
        var idx = 0
        while (idx < targets.size) {
            val target = targets[idx]
            idx++
            val key = target.activeId to target.optionTypeId
            if (!triedKeys.add(key)) continue

            // Phase C1 is strictly Classic Binary. Fail closed if the live
            // initialization catalog resolves any non-Binary contract.
            if (target.optionTypeId != 1) {
                throw IllegalStateException(
                    "Broker catalog returned option_type_id=${target.optionTypeId}; Phase C1 permits Binary only (1)"
                )
            }
            val effectiveExpirySec = requestedExpirySeconds
            val nowSec = serverNowEpochSec()
            val (expiredSec, optionTypeId) = IqOptionProtocolCodec.computeExpirationTimestamp(nowSec, effectiveExpirySec)
            if (optionTypeId != 1) {
                throw IllegalStateException(
                    "Calculated option_type_id=$optionTypeId is not Classic Binary; order blocked"
                )
            }
            val body = IqOptionProtocolCodec.buildOpenOptionBody(
                practiceBalanceId = balId,
                activeId = target.activeId,
                optionTypeId = optionTypeId,
                direction = direction,
                expiredEpochSec = expiredSec,
                amount = amount,
                profitPercent = target.profitPercent
            )
            val resp = sendMessage("binary-options.open-option", body, version = "1.0")
            val ack = IqOptionProtocolCodec.parseOpenOptionResponse(
                frame = resp,
                expiredEpochSec = expiredSec,
                optionTypeId = optionTypeId,
                activeId = target.activeId,
                fallbackEntryPrice = fallbackEntryPrice
            )
            val targetLabel = if (target.isOtc && !IqOptionProtocolCodec.isExplicitOtcInstrument(instrument)) {
                "$instrument (OTC #${target.activeId})"
            } else {
                instrument
            }

            if (ack.accepted) {
                activeIdCache[instrument] = target.activeId
                activeLabelCache[instrument] = targetLabel
                refreshPracticeBalance()
                return@runCatching ack.copy(
                    activeLabel = targetLabel,
                    profitPercent = target.profitPercent
                )
            }

            lastRejectedAck = ack.copy(activeLabel = targetLabel)
            if (!IqOptionProtocolCodec.isRetryableAvailabilityError(ack.rejectedReason)) {
                return@runCatching lastRejectedAck
            }

            if (!refreshedOnce) {
                refreshedOnce = true
                val freshSnap = runCatching { ensureInitializationData(force = true) }.getOrNull()
                if (freshSnap != null) {
                    snap = freshSnap
                    val freshTargets = IqOptionProtocolCodec.resolveTradableTargets(
                        instrument = instrument,
                        expirySeconds = requestedExpirySeconds,
                        initSnapshot = freshSnap,
                        cachedActiveId = null,
                        fallbackProfitPercent = defaultProfit,
                        allowedOptionTypeIds = allowedOptionTypes,
                        allowStaticFallback = false
                    )
                    if (freshTargets.isNotEmpty()) {
                        targets = targets + freshTargets
                    }
                }
            }
        }

        // Do not silently switch product types after a rejected order.
        // Digital orders are handled only by the explicit DIGITAL branch above.
        val openHints = IqOptionProtocolCodec.summarizeOpenSupportedPairs(snap)
        val hintText = if (openHints.isNotEmpty()) {
            " • คู่ที่เปิดเทรดได้ตอนนี้: ${openHints.take(5).joinToString(", ")}"
        } else {
            ""
        }
        val baseReject = lastRejectedAck?.rejectedReason
            ?: "สินทรัพย์ $instrument ปิดชั่วคราวบน IQ Option"

        (lastRejectedAck ?: IqOptionOrderAck(
            brokerOrderId = "",
            entryPrice = fallbackEntryPrice,
            expiresAtSec = serverNowEpochSec() + expirySeconds,
            optionTypeId = allowedOptionTypes.first(),
            activeId = resolvedActiveId(instrument)
        )).copy(rejectedReason = "$baseReject$hintText")
    }

    private suspend fun tryPlaceDigitalOption(
        balId: Long,
        instrument: String,
        direction: String,
        amount: Double,
        expirySeconds: Int,
        fallbackEntryPrice: Double
    ): IqOptionOrderAck? {
        val underlyingResp = sendMessage(
            "digital-option-instruments.get-underlying-list",
            JSONObject().put("filter_suspended", true),
            version = "1.0",
            timeoutMs = 5_000L
        )
        val underlyingArr = underlyingResp.optJSONObject("msg")?.optJSONArray("underlying") ?: return null
        val baseTicker = IqOptionProtocolCodec.normalizeTicker(instrument)
        val explicitOtc = baseTicker.endsWith("-OTC")
        val rootTicker = baseTicker.removeSuffix("-OTC")
        val otcTicker = "$rootTicker-OTC"

        val candidateUnderlyings = mutableListOf<Pair<Int, String>>()
        for (pass in 0..1) {
            for (i in 0 until underlyingArr.length()) {
                val item = underlyingArr.optJSONObject(i) ?: continue
                if (item.optBoolean("is_suspended", false)) continue
                val aid = item.optInt("active_id", -1)
                if (aid <= 0) continue
                val name = IqOptionProtocolCodec.normalizeTicker(item.optString("name", ""))
                val matches = when {
                    explicitOtc -> pass == 0 && name == otcTicker
                    pass == 0 -> name == rootTicker
                    else -> name == otcTicker
                }
                if (matches) {
                    val label = if (name.endsWith("-OTC") && !explicitOtc) "$instrument (Digital OTC #$aid)" else "$instrument (Digital #$aid)"
                    candidateUnderlyings.add(aid to label)
                }
            }
        }

        val nowSec = serverNowEpochSec()
        for ((aid, label) in candidateUnderlyings) {
            val instResp = sendMessage(
                "digital-option-instruments.get-instruments",
                JSONObject()
                    .put("instrument_type", "digital-option")
                    .put("asset_id", aid),
                version = "1.0",
                timeoutMs = 5_000L
            )
            val instArr = instResp.optJSONObject("msg")?.optJSONArray("instruments")
            val picked = IqOptionProtocolCodec.selectDigitalInstrument(
                instrumentsArray = instArr,
                activeId = aid,
                activeLabel = label,
                direction = direction,
                periodSec = expirySeconds,
                spotPrice = fallbackEntryPrice,
                nowEpochSec = nowSec
            ) ?: continue

            val roundedAmount = (amount * 100.0).roundToLong() / 100.0
            val amountStr = if (roundedAmount % 1.0 == 0.0) roundedAmount.toLong().toString() else roundedAmount.toString()
            val placeBody = JSONObject()
                .put("user_balance_id", balId)
                .put("instrument_id", picked.instrumentId)
                .put("amount", amountStr)
                .put("asset_id", aid)
                .put("instrument_index", picked.instrumentIndex)

            var lastDigitalError: String? = null
            for (ver in listOf("1.0", "2.0")) {
                val placeResp = sendMessage("digital-options.place-digital-option", placeBody, version = ver, timeoutMs = 8_000L)
                val statusCode = placeResp.optInt("status", 0)
                val msgObj = placeResp.optJSONObject("msg")
                val rawMsgVal = placeResp.opt("msg")
                val digId = msgObj?.opt("id")?.toString()?.takeIf { it.isNotBlank() && it != "null" }
                    ?: if (msgObj == null && rawMsgVal != null && rawMsgVal !is Boolean && rawMsgVal !is JSONArray) {
                        rawMsgVal.toString().takeIf { it.isNotBlank() && it != "null" && it.all { ch -> ch.isDigit() } }
                    } else null

                if (statusCode < 4000 && digId != null) {
                    digitalOrderMap[digId] = roundedAmount
                    return IqOptionOrderAck(
                        brokerOrderId = digId,
                        entryPrice = fallbackEntryPrice,
                        expiresAtSec = picked.expirationSec,
                        optionTypeId = 8,
                        activeId = aid,
                        rejectedReason = null,
                        activeLabel = label,
                        profitPercent = 85,
                        isDigital = true
                    )
                }
                lastDigitalError = msgObj?.optString("message", "")?.takeIf { it.isNotBlank() }
                    ?: msgObj?.optString("reason", "")?.takeIf { it.isNotBlank() }
                    ?: rawMsgVal?.toString()?.takeIf { it.isNotBlank() && it != "null" && it != "false" }
            }
            if (!lastDigitalError.isNullOrBlank() && !IqOptionProtocolCodec.isRetryableAvailabilityError(lastDigitalError)) {
                return IqOptionOrderAck(
                    brokerOrderId = "",
                    entryPrice = fallbackEntryPrice,
                    expiresAtSec = picked.expirationSec,
                    optionTypeId = 8,
                    activeId = aid,
                    rejectedReason = lastDigitalError,
                    activeLabel = label
                )
            }
        }
        return null
    }

    suspend fun queryOptionResult(
        optionId: String,
        stake: Double,
        fallbackEntryPrice: Double
    ): Result<IqOptionSettlement?> = runCatching {
        closedOptions[optionId]?.let { cached ->
            IqOptionProtocolCodec.parseOptionSettlement(cached, stake, fallbackEntryPrice)?.let { settlement ->
                // Never let a cached payload for another option finalize this order.
                if (settlement.optionId != optionId) return@runCatching null
                refreshPracticeBalance()
                return@runCatching settlement
            }
        }
        closedPositions[optionId]?.let { pos ->
            parseDigitalPositionSettlement(optionId, pos, stake, fallbackEntryPrice)?.let {
                refreshPracticeBalance()
                return@runCatching it
            }
        }
        if (!isConnected) return@runCatching null

        if (digitalOrderMap.containsKey(optionId)) {
            val balId = practiceBalanceId ?: return@runCatching null
            val histResp = sendMessage(
                "portfolio.get-history-positions",
                JSONObject()
                    .put("user_balance_id", balId)
                    .put("instrument_types", JSONArray().put("digital-option"))
                    .put("limit", 15),
                version = "2.0",
                timeoutMs = 6_000L
            )
            val posArr = histResp.optJSONObject("msg")?.optJSONArray("positions")
            if (posArr != null) {
                for (i in 0 until posArr.length()) {
                    val pos = posArr.optJSONObject(i) ?: continue
                    val extId = pos.opt("external_id")?.toString()
                    val pid = pos.opt("id")?.toString()
                    val orderIds = pos.optJSONObject("raw_event")?.optJSONArray("order_ids")?.toString().orEmpty()
                    if (extId == optionId || pid == optionId || orderIds.contains(optionId)) {
                        parseDigitalPositionSettlement(optionId, pos, stake, fallbackEntryPrice)?.let {
                            refreshPracticeBalance()
                            return@runCatching it
                        }
                    }
                }
            }
            return@runCatching null
        }

        val numericId = optionId.toLongOrNull()
        val body = JSONObject().apply {
            if (numericId != null) put("option_id", numericId) else put("option_id", optionId)
        }
        val resp = sendMessage("binary-options.get-option", body, version = "1.0")
        val msgObj = resp.optJSONObject("msg") ?: return@runCatching null
        val settled = IqOptionProtocolCodec.parseOptionSettlement(msgObj, stake, fallbackEntryPrice)
        // Broker lookup must be correlated to the exact requested Order ID.
        // A valid closed payload for a different option is not settlement evidence.
        if (settled != null && settled.optionId != optionId) return@runCatching null
        if (settled != null) {
            refreshPracticeBalance()
        }
        settled
    }

    private fun parseDigitalPositionSettlement(
        optionId: String,
        pos: JSONObject,
        fallbackStake: Double,
        fallbackEntryPrice: Double
    ): IqOptionSettlement? {
        val status = pos.optString("status", "").lowercase()
        if (status != "closed") return null
        val invest = pos.optDouble("invest", Double.NaN).takeIf { !it.isNaN() && it > 0.0 } ?: fallbackStake
        val closeProfit = pos.optDouble("close_profit", Double.NaN)
        val rawPnl = when {
            !closeProfit.isNaN() -> closeProfit - invest
            !pos.optDouble("pnl", Double.NaN).isNaN() -> pos.optDouble("pnl", 0.0)
            else -> 0.0
        }
        val roundedPnl = (rawPnl * 100.0).roundToLong() / 100.0
        val openQ = pos.optDouble("open_quote", Double.NaN).takeIf { !it.isNaN() && it > 0.0 } ?: fallbackEntryPrice
        val closeQ = pos.optDouble("close_quote", Double.NaN).takeIf { !it.isNaN() && it > 0.0 } ?: openQ
        return IqOptionSettlement(
            optionId = optionId,
            won = roundedPnl >= 0.0,
            isDraw = kotlin.math.abs(roundedPnl) < 0.01,
            pnl = roundedPnl,
            entryPrice = openQ,
            exitPrice = closeQ
        )
    }

    fun disconnect() {
        isConnected = false
        currentSsid = ""
        practiceBalanceId = null
        currentSessionId = ""
        initSnapshot = null
        serverClockOffsetMs = 0L
        tickListener = null
        disconnectListener = null
        failPendingRequests("Disconnected")
        webSocket?.close(1000, "Practice session closed")
        webSocket = null
    }
}
