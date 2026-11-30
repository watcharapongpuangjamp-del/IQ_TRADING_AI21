package com.example.data.remote

import com.example.model.BackendHealthState
import com.example.model.BackendOrderSummary
import com.example.model.BacktestReport
import com.example.model.BrokerDryRunReport
import com.example.model.IQAirReport
import com.example.model.Candle
import com.example.model.ExecutionMode
import com.example.model.LiveReadinessReport
import com.example.model.MlDriftReport
import com.example.model.MlModelSummary
import com.example.model.OrderLifecycleEvent
import com.example.model.PerformanceAnalyticsReport
import com.example.model.PracticeSessionState
import com.example.model.ReconcileSummary
import com.example.model.RiskPolicy
import com.example.model.StrategyConfig
import com.example.model.StrategySelectionReport
import com.example.model.SystemDiagnosticsReport
import com.example.security.SecretRedactor
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.CancellationException
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response as OkResponse
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Path
import retrofit2.http.Query
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

interface FastApiTradingApi {
    @GET("api/v1/health")
    suspend fun getHealth(
        @Header("Authorization") authHeader: String?
    ): Response<HealthResponseDto>

    @GET("api/v1/account/balance")
    suspend fun getPracticeBalance(
        @Header("Authorization") authHeader: String?
    ): Response<PracticeBalanceDto>

    @GET("api/v1/market/assets")
    suspend fun getBrokerAssets(@Header("Authorization") authHeader: String?): Response<List<BrokerAssetDto>>

    @GET("api/v1/market/assets/{instrument}/status")
    suspend fun getBrokerAssetStatus(
        @Header("Authorization") authHeader: String?,
        @Path("instrument") instrument: String
    ): Response<BrokerAssetStatusDto>

    @GET("api/v1/market/payout")
    suspend fun getBrokerPayout(
        @Header("Authorization") authHeader: String?,
        @Query("instrument") instrument: String,
        @Query("expiration_seconds") expirationSeconds: Int
    ): Response<BrokerPayoutDto>

    @GET("api/v1/market/ticks")
    suspend fun getBrokerTicks(
        @Header("Authorization") authHeader: String?,
        @Query("instrument") instrument: String,
        @Query("seconds") seconds: Double = 1.0
    ): Response<List<BrokerTickDto>>

    @GET("api/v1/candles")
    suspend fun getCandles(
        @Header("Authorization") authHeader: String?,
        @Query("instrument") instrument: String,
        @Query("timeframe") timeframe: String,
        @Query("limit") limit: Int = 80
    ): Response<List<CandleDto>>

    @GET("api/v1/candles/history")
    suspend fun getCandleHistory(
        @Header("Authorization") authHeader: String?,
        @Query("instrument") instrument: String,
        @Query("timeframe") timeframe: String,
        @Query("limit") limit: Int = 120
    ): Response<List<CandleDto>>

    @GET("api/v1/market/intelligence")
    suspend fun getMarketIntelligence(
        @Header("Authorization") authHeader: String?,
        @Query("instrument") instrument: String
    ): Response<MarketIntelligenceResponseDto>

    @POST("api/v1/replay/start")
    suspend fun startReplay(
        @Header("Authorization") authHeader: String?,
        @Body request: ReplayStartRequestDto
    ): Response<ReplayEvaluationResponseDto>

    @POST("api/v1/replay/step")
    suspend fun stepReplay(
        @Header("Authorization") authHeader: String?,
        @Body request: ReplayStepRequestDto
    ): Response<ReplayEvaluationResponseDto>

    @POST("api/v1/replay/reset")
    suspend fun resetReplay(
        @Header("Authorization") authHeader: String?
    ): Response<ReplayEvaluationResponseDto>

    @GET("api/v1/state")
    suspend fun getTradingState(
        @Header("Authorization") authHeader: String?
    ): Response<TradingStateDto>

    @PUT("api/v1/strategy")
    suspend fun updateStrategy(
        @Header("Authorization") authHeader: String?,
        @Body params: StrategyParametersDto
    ): Response<StrategyParametersDto>

    @PUT("api/v1/risk/policy")
    suspend fun updateRiskPolicy(
        @Header("Authorization") authHeader: String?,
        @Body policy: RiskPolicyDto
    ): Response<RiskPolicyDto>

    @POST("api/v1/risk/emergency-stop")
    suspend fun triggerEmergencyStop(
        @Header("Authorization") authHeader: String?
    ): Response<RiskPolicyDto>

    @POST("api/v1/risk/reset-emergency-stop")
    suspend fun resetEmergencyStop(
        @Header("Authorization") authHeader: String?
    ): Response<RiskPolicyDto>

    @POST("api/v1/mode")
    suspend fun switchMode(
        @Header("Authorization") authHeader: String?,
        @Body payload: ModeSwitchRequestDto
    ): Response<HealthResponseDto>

    @POST("api/v1/orders")
    suspend fun submitOrder(
        @Header("Authorization") authHeader: String?,
        @Body request: OrderSubmitRequestDto
    ): Response<OrderSubmitResponseDto>

    @GET("api/v1/orders")
    suspend fun listOrders(
        @Header("Authorization") authHeader: String?,
        @Query("limit") limit: Int = 50
    ): Response<List<OrderSubmitResponseDto>>

    @GET("api/v1/orders/{orderId}/events")
    suspend fun getOrderLifecycleEvents(
        @Header("Authorization") authHeader: String?,
        @Path("orderId") orderId: String
    ): Response<List<OrderLifecycleEventDto>>

    @POST("api/v1/trading/reconcile")
    suspend fun reconcileAllOrders(
        @Header("Authorization") authHeader: String?
    ): Response<ReconcileSummaryDto>

    @POST("api/v1/orders/{orderId}/reconcile")
    suspend fun reconcileSingleOrder(
        @Header("Authorization") authHeader: String?,
        @Path("orderId") orderId: String
    ): Response<ReconcileSummaryDto>

    @GET("api/v1/ml/models")
    suspend fun listMlModels(
        @Header("Authorization") authHeader: String?,
        @Query("instrument") instrument: String? = null,
        @Query("limit") limit: Int = 25
    ): Response<List<ModelRegistryItemDto>>

    @GET("api/v1/ml/active")
    suspend fun getActiveMlModel(
        @Header("Authorization") authHeader: String?,
        @Query("instrument") instrument: String,
        @Query("timeframe") timeframe: String = "1m"
    ): Response<ModelRegistryItemDto?>

    @POST("api/v1/ml/train")
    suspend fun trainMlModel(
        @Header("Authorization") authHeader: String?,
        @Body payload: TrainModelRequestDto
    ): Response<ModelRegistryItemDto>

    @POST("api/v1/ml/models/{modelId}/promote")
    suspend fun promoteMlModel(
        @Header("Authorization") authHeader: String?,
        @Path("modelId") modelId: String,
        @Body payload: PromoteModelRequestDto
    ): Response<ModelRegistryItemDto>

    @POST("api/v1/ml/models/{modelId}/drift-check")
    suspend fun checkModelDrift(
        @Header("Authorization") authHeader: String?,
        @Path("modelId") modelId: String
    ): Response<ModelDriftCheckResponseDto>

    @POST("api/v1/ml/models/{modelId}/rollback")
    suspend fun rollbackMlModel(
        @Header("Authorization") authHeader: String?,
        @Path("modelId") modelId: String,
        @Body payload: RollbackModelRequestDto
    ): Response<ModelRegistryItemDto>

    @GET("api/v1/strategies")
    suspend fun listStrategies(
        @Header("Authorization") authHeader: String?,
        @Query("instrument") instrument: String,
        @Query("timeframe") timeframe: String
    ): Response<StrategySelectionReportDto>

    @POST("api/v1/strategies/select")
    suspend fun selectStrategy(
        @Header("Authorization") authHeader: String?,
        @Body payload: SelectStrategyRequestDto
    ): Response<StrategySelectionReportDto>

    @GET("api/v1/trading/performance")
    suspend fun getTradingPerformance(
        @Header("Authorization") authHeader: String?,
        @Query("mode") mode: String = "SIMULATION"
    ): Response<TradingPerformanceResponseDto>

    @POST("api/v1/backtest/run")
    suspend fun runBacktest(
        @Header("Authorization") authHeader: String?,
        @Body payload: BacktestRunRequestDto
    ): Response<BacktestRunResponseDto>

    @GET("api/v1/trading/live-readiness")
    suspend fun getLiveReadiness(
        @Header("Authorization") authHeader: String?
    ): Response<LiveReadinessResponseDto>

    @GET("api/v1/system/diagnostics")
    suspend fun getSystemDiagnostics(
        @Header("Authorization") authHeader: String?,
        @Query("instrument") instrument: String = "EUR/USD",
        @Query("timeframe") timeframe: String = "1m"
    ): Response<SystemDiagnosticsResponseDto>

    @POST("api/v1/trading/broker-dry-run")
    suspend fun runBrokerDryRun(
        @Header("Authorization") authHeader: String?,
        @Body payload: BrokerDryRunRequestDto
    ): Response<BrokerDryRunResponseDto>

    @GET("api/v1/market/iqair")
    suspend fun getAirQuality(
        @Header("Authorization") authHeader: String?,
        @Query("city") city: String = "London",
        @Query("state") state: String = "London",
        @Query("country") country: String = "United Kingdom"
    ): Response<IQAirResponseDto>

    @POST("api/v1/auth/practice-login")
    suspend fun practiceLogin(
        @Header("Authorization") authHeader: String?,
        @Body payload: PracticeLoginRequestDto
    ): Response<PracticeSessionResponseDto>

    @GET("api/v1/auth/practice-status")
    suspend fun getPracticeStatus(
        @Header("Authorization") authHeader: String?
    ): Response<PracticeSessionResponseDto>

    @POST("api/v1/auth/practice-logout")
    suspend fun practiceLogout(
        @Header("Authorization") authHeader: String?
    ): Response<PracticeSessionResponseDto>
}

class BackendConnectorClient {

    private val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    private val tickAdapter = moshi.adapter(WebSocketTickDto::class.java)
    private val signalWsAdapter = moshi.adapter(WebSocketSignalDto::class.java)
    private val systemWsAdapter = moshi.adapter(WebSocketSystemDto::class.java)
    private val strategyReportAdapter = moshi.adapter(StrategySelectionReportDto::class.java)
    private val intelligenceAdapter = moshi.adapter(MarketIntelligenceResponseDto::class.java)
    private val modelAdapter = moshi.adapter(ModelRegistryItemDto::class.java)
    private val driftReportAdapter = moshi.adapter(ModelDriftCheckResponseDto::class.java)
    private val orderResponseAdapter = moshi.adapter(OrderSubmitResponseDto::class.java)
    private val reconcileAdapter = moshi.adapter(ReconcileSummaryDto::class.java)
    private val performanceAdapter = moshi.adapter(TradingPerformanceResponseDto::class.java)
    private val backtestAdapter = moshi.adapter(BacktestRunResponseDto::class.java)
    private val diagnosticsAdapter = moshi.adapter(SystemDiagnosticsResponseDto::class.java)
    private val dryRunAdapter = moshi.adapter(BrokerDryRunResponseDto::class.java)
    private val practiceSessionAdapter = moshi.adapter(PracticeSessionResponseDto::class.java)

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private var activeWebSocket: WebSocket? = null
    private var signalWebSocket: WebSocket? = null
    private var systemWebSocket: WebSocket? = null

    fun isValidHttpUrl(url: String): Boolean {
        val trimmed = url.trim()
        return trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("http://", ignoreCase = true)
    }

    fun isValidWsUrl(url: String): Boolean {
        val trimmed = url.trim()
        return trimmed.startsWith("wss://", ignoreCase = true) ||
            trimmed.startsWith("ws://", ignoreCase = true)
    }

    fun isLoopbackHost(url: String): Boolean {
        val host = try {
            URI(url.trim()).host?.lowercase().orEmpty()
        } catch (_: Exception) {
            ""
        }
        return host == "localhost" || host == "127.0.0.1" || host == "10.0.2.2" || host == "::1" || host == "[::1]"
    }

    /**
     * Prevents accidental cleartext transmission of Bearer tokens over remote http:// or ws://.
     * Localhost / emulator loopback (10.0.2.2) remains permitted for local development.
     */
    fun isSafeTokenTransport(url: String, hasToken: Boolean): Boolean {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return false
        if (trimmed.startsWith("https://", ignoreCase = true) || trimmed.startsWith("wss://", ignoreCase = true)) {
            return true
        }
        if (!hasToken) {
            return isValidHttpUrl(trimmed) || isValidWsUrl(trimmed)
        }
        return (isValidHttpUrl(trimmed) || isValidWsUrl(trimmed)) && isLoopbackHost(trimmed)
    }

    fun resolveWebSocketUrl(
        baseUrl: String,
        explicitWsUrl: String,
        instrument: String,
        timeframe: String
    ): String? {
        val encodedTf = URLEncoder.encode(timeframe, StandardCharsets.UTF_8.name())
        val rawWs = explicitWsUrl.trim()
        val baseHost = when {
            isValidWsUrl(rawWs) -> rawWs.trimEnd('/')
            isValidHttpUrl(baseUrl) -> {
                val trimmed = baseUrl.trim().trimEnd('/')
                if (trimmed.startsWith("https://", ignoreCase = true)) {
                    "wss://" + trimmed.removePrefix("https://").removePrefix("HTTPS://")
                } else {
                    "ws://" + trimmed.removePrefix("http://").removePrefix("HTTP://")
                }
            }
            else -> return null
        }

        return if (baseHost.contains("/ws/market")) {
            val noQuery = baseHost.substringBefore("?")
            "$noQuery?timeframe=$encodedTf"
        } else {
            "$baseHost/ws/market/$instrument?timeframe=$encodedTf"
        }
    }

    fun parseWebSocketTick(rawJson: String): WebSocketTickDto? {
        return try {
            tickAdapter.fromJson(rawJson)
        } catch (_: Exception) {
            null
        }
    }

    fun parseMarketIntelligenceJson(rawJson: String): MarketIntelligenceResponseDto? {
        return try {
            intelligenceAdapter.fromJson(rawJson)
        } catch (_: Exception) {
            null
        }
    }

    fun parseModelRegistryItemJson(rawJson: String): ModelRegistryItemDto? {
        return try {
            modelAdapter.fromJson(rawJson)
        } catch (_: Exception) {
            null
        }
    }

    fun parseModelDriftCheckJson(rawJson: String): ModelDriftCheckResponseDto? {
        return try {
            driftReportAdapter.fromJson(rawJson)
        } catch (_: Exception) {
            null
        }
    }

    fun parseOrderSubmitResponseJson(rawJson: String): OrderSubmitResponseDto? {
        return try {
            orderResponseAdapter.fromJson(rawJson)
        } catch (_: Exception) {
            null
        }
    }

    fun parseReconcileSummaryJson(rawJson: String): ReconcileSummaryDto? {
        return try {
            reconcileAdapter.fromJson(rawJson)
        } catch (_: Exception) {
            null
        }
    }

    fun parseStrategySelectionReportJson(rawJson: String): StrategySelectionReportDto? {
        return try {
            strategyReportAdapter.fromJson(rawJson)
        } catch (_: Exception) {
            null
        }
    }

    fun parseWebSocketSignalJson(rawJson: String): WebSocketSignalDto? {
        return try {
            signalWsAdapter.fromJson(rawJson)
        } catch (_: Exception) {
            null
        }
    }

    fun parseWebSocketSystemJson(rawJson: String): WebSocketSystemDto? {
        return try {
            systemWsAdapter.fromJson(rawJson)
        } catch (_: Exception) {
            null
        }
    }

    fun resolveChannelWsUrl(
        baseUrl: String,
        explicitWsUrl: String,
        channelPath: String
    ): String? {
        val rawWs = explicitWsUrl.trim()
        val hostBase = when {
            isValidWsUrl(rawWs) -> rawWs.substringBefore("/ws/").trimEnd('/')
            isValidHttpUrl(baseUrl) -> {
                val trimmed = baseUrl.trim().trimEnd('/')
                if (trimmed.startsWith("https://", ignoreCase = true)) {
                    "wss://" + trimmed.removePrefix("https://").removePrefix("HTTPS://")
                } else {
                    "ws://" + trimmed.removePrefix("http://").removePrefix("HTTP://")
                }
            }
            else -> return null
        }
        val normalizedPath = if (channelPath.startsWith("/")) channelPath else "/$channelPath"
        return "$hostBase$normalizedPath"
    }

    fun computeWsReconnectDelayMs(attempt: Int): Long {
        val shift = attempt.coerceIn(0, 5)
        return minOf(30_000L, 1_000L * (1L shl shift))
    }

    private fun buildAuthHeader(baseUrl: String, bearerToken: String?): String? {
        val trimmed = bearerToken?.trim()?.takeIf { it.isNotBlank() } ?: return null
        requireSafeTokenTransport(baseUrl, trimmed)
        return "Bearer $trimmed"
    }

    private fun requireSafeTokenTransport(baseUrl: String, bearerToken: String?) {
        val hasToken = !bearerToken.isNullOrBlank()
        if (!isSafeTokenTransport(baseUrl, hasToken)) {
            throw IllegalStateException("Blocked cleartext Bearer token over remote HTTP/WS URL (use https:// or wss://).")
        }
    }

    private fun buildApi(baseUrl: String): FastApiTradingApi {
        val normalized = if (baseUrl.trim().endsWith("/")) baseUrl.trim() else "${baseUrl.trim()}/"
        return Retrofit.Builder()
            .baseUrl(normalized)
            .client(httpClient)
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
            .create(FastApiTradingApi::class.java)
    }

    suspend fun checkHealth(baseUrl: String, bearerToken: String?): BackendHealthState {
        if (!isValidHttpUrl(baseUrl)) {
            return BackendHealthState(
                connected = false,
                connectorName = "Local Simulation Engine",
                supportedCapabilities = listOf("SIMULATION_STREAM", "TECHNICAL_ANALYSIS", "PAPER_ORDERS"),
                liveAuthorized = false,
                statusMessage = "ยังไม่ได้กำหนด FastAPI URL (ทำงานในโหมด Simulation อิสระ)"
            )
        }
        val hasToken = !bearerToken.isNullOrBlank()
        if (!isSafeTokenTransport(baseUrl, hasToken)) {
            return BackendHealthState(
                connected = false,
                connectorName = "TLS Guard Blocked",
                liveAuthorized = false,
                statusMessage = "ไม่อนุญาตส่ง Bearer Token ผ่าน http:// ไปยังโฮสต์ภายนอก — กรุณาเปลี่ยนเป็น https://"
            )
        }
        return try {
            val response = buildApi(baseUrl).getHealth(buildAuthHeader(baseUrl, bearerToken))
            if (response.isSuccessful && response.body() != null) {
                val body = response.body()!!
                BackendHealthState(
                    connected = true,
                    connectorName = body.connector,
                    supportedCapabilities = body.capabilities.ifEmpty { listOf("MARKET_DATA", "SIGNALS") },
                    liveAuthorized = body.live_authorized,
                    statusMessage = "เชื่อมต่อ FastAPI สำเร็จ (${body.execution_mode})"
                )
            } else {
                BackendHealthState(
                    connected = false,
                    connectorName = "Disconnected",
                    liveAuthorized = false,
                    statusMessage = "Backend ตอบกลับรหัส HTTP ${response.code()} — ใช้ Simulation แทน"
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val safeError = SecretRedactor.redact(e.localizedMessage, bearerToken).ifBlank { "Connection failed" }
            BackendHealthState(
                connected = false,
                connectorName = "Offline Fallback",
                liveAuthorized = false,
                statusMessage = "ไม่สามารถติดต่อ FastAPI: $safeError"
            )
        }
    }

    suspend fun fetchBrokerAssets(baseUrl: String, bearerToken: String?): Result<List<BrokerAssetDto>> = safeCall {
        val response = buildApi(baseUrl).getBrokerAssets(buildAuthHeader(baseUrl, bearerToken))
        if (response.isSuccessful && response.body() != null) response.body()!!
        else throw IllegalStateException("Broker asset catalog HTTP ${response.code()}")
    }

    suspend fun fetchBrokerAssetStatus(baseUrl: String, bearerToken: String?, instrument: String): Result<BrokerAssetStatusDto> = safeCall {
        val response = buildApi(baseUrl).getBrokerAssetStatus(buildAuthHeader(baseUrl, bearerToken), instrument)
        if (response.isSuccessful && response.body() != null) response.body()!!
        else throw IllegalStateException("Broker asset status HTTP ${response.code()}")
    }

    suspend fun fetchBrokerPayout(baseUrl: String, bearerToken: String?, instrument: String, expirationSeconds: Int): Result<BrokerPayoutDto> = safeCall {
        val response = buildApi(baseUrl).getBrokerPayout(buildAuthHeader(baseUrl, bearerToken), instrument, expirationSeconds)
        if (response.isSuccessful && response.body() != null) response.body()!!
        else throw IllegalStateException("Broker payout HTTP ${response.code()}")
    }

    suspend fun fetchBrokerTicks(baseUrl: String, bearerToken: String?, instrument: String, seconds: Double = 1.0): Result<List<BrokerTickDto>> = safeCall {
        val response = buildApi(baseUrl).getBrokerTicks(buildAuthHeader(baseUrl, bearerToken), instrument, seconds)
        if (response.isSuccessful && response.body() != null) response.body()!!
        else throw IllegalStateException("Broker tick stream HTTP ${response.code()}")
    }

    suspend fun fetchPracticeBalance(
        baseUrl: String,
        bearerToken: String?
    ): Result<PracticeBalanceDto> = safeCall {
        val response = buildApi(baseUrl).getPracticeBalance(buildAuthHeader(baseUrl, bearerToken))
        if (response.isSuccessful && response.body() != null) {
            response.body()!!
        } else {
            throw IllegalStateException("Practice balance HTTP ${response.code()}")
        }
    }

    suspend fun fetchCandles(
        baseUrl: String,
        bearerToken: String?,
        instrument: String,
        timeframe: String,
        limit: Int = 80
    ): Result<List<Candle>> = safeCall {
        val response = buildApi(baseUrl).getCandles(buildAuthHeader(baseUrl, bearerToken), instrument, timeframe, limit)
        if (response.isSuccessful && response.body() != null) {
            response.body()!!.map { it.toDomain() }
        } else {
            throw IllegalStateException("HTTP ${response.code()}")
        }
    }

    suspend fun fetchCandleHistory(
        baseUrl: String,
        bearerToken: String?,
        instrument: String,
        timeframe: String,
        limit: Int = 120
    ): Result<List<Candle>> = safeCall {
        val response = buildApi(baseUrl).getCandleHistory(buildAuthHeader(baseUrl, bearerToken), instrument, timeframe, limit)
        if (response.isSuccessful && response.body() != null) {
            response.body()!!.map { it.toDomain() }
        } else {
            throw IllegalStateException("HTTP ${response.code()}")
        }
    }

    suspend fun fetchMarketIntelligence(
        baseUrl: String,
        bearerToken: String?,
        instrument: String
    ): Result<MarketIntelligenceResponseDto> = safeCall {
        val response = buildApi(baseUrl).getMarketIntelligence(buildAuthHeader(baseUrl, bearerToken), instrument)
        if (response.isSuccessful && response.body() != null) {
            response.body()!!
        } else {
            throw IllegalStateException("Intelligence HTTP ${response.code()}")
        }
    }

    suspend fun startReplay(
        baseUrl: String,
        bearerToken: String?,
        instrument: String,
        totalBars: Int = 240,
        initialWindow: Int = 180
    ): Result<ReplayEvaluationResponseDto> = safeCall {
        val response = buildApi(baseUrl).startReplay(
            buildAuthHeader(baseUrl, bearerToken),
            ReplayStartRequestDto(instrument = instrument, total_bars = totalBars, initial_window = initialWindow)
        )
        if (response.isSuccessful && response.body() != null) {
            response.body()!!
        } else {
            throw IllegalStateException("Replay start HTTP ${response.code()}")
        }
    }

    suspend fun stepReplay(
        baseUrl: String,
        bearerToken: String?,
        steps: Int = 1
    ): Result<ReplayEvaluationResponseDto> = safeCall {
        val response = buildApi(baseUrl).stepReplay(
            buildAuthHeader(baseUrl, bearerToken),
            ReplayStepRequestDto(steps = steps)
        )
        if (response.isSuccessful && response.body() != null) {
            response.body()!!
        } else {
            throw IllegalStateException("Replay step HTTP ${response.code()}")
        }
    }

    suspend fun resetReplay(
        baseUrl: String,
        bearerToken: String?
    ): Result<ReplayEvaluationResponseDto> = safeCall {
        val response = buildApi(baseUrl).resetReplay(buildAuthHeader(baseUrl, bearerToken))
        if (response.isSuccessful && response.body() != null) {
            response.body()!!
        } else {
            throw IllegalStateException("Replay reset HTTP ${response.code()}")
        }
    }

    suspend fun fetchTradingState(
        baseUrl: String,
        bearerToken: String?
    ): Result<TradingStateDto> = safeCall {
        val response = buildApi(baseUrl).getTradingState(buildAuthHeader(baseUrl, bearerToken))
        if (response.isSuccessful && response.body() != null) {
            response.body()!!
        } else {
            throw IllegalStateException("State HTTP ${response.code()}")
        }
    }

    suspend fun syncStrategy(
        baseUrl: String,
        bearerToken: String?,
        strategy: StrategyConfig
    ): Result<StrategyParametersDto> = safeCall {
        val response = buildApi(baseUrl).updateStrategy(
            buildAuthHeader(baseUrl, bearerToken),
            StrategyParametersDto.fromDomain(strategy)
        )
        if (response.isSuccessful && response.body() != null) {
            response.body()!!
        } else {
            throw IllegalStateException("Strategy sync HTTP ${response.code()}")
        }
    }

    suspend fun syncRiskPolicy(
        baseUrl: String,
        bearerToken: String?,
        policy: RiskPolicy
    ): Result<RiskPolicyDto> = safeCall {
        val response = buildApi(baseUrl).updateRiskPolicy(
            buildAuthHeader(baseUrl, bearerToken),
            RiskPolicyDto.fromDomain(policy)
        )
        if (response.isSuccessful && response.body() != null) {
            response.body()!!
        } else {
            throw IllegalStateException("Risk policy sync HTTP ${response.code()}")
        }
    }

    suspend fun syncEmergencyStop(
        baseUrl: String,
        bearerToken: String?,
        stopped: Boolean
    ): Result<RiskPolicyDto> = safeCall {
        val api = buildApi(baseUrl)
        val auth = buildAuthHeader(baseUrl, bearerToken)
        val response = if (stopped) api.triggerEmergencyStop(auth) else api.resetEmergencyStop(auth)
        if (response.isSuccessful && response.body() != null) {
            response.body()!!
        } else {
            throw IllegalStateException("Emergency stop sync HTTP ${response.code()}")
        }
    }

    suspend fun switchMode(
        baseUrl: String,
        bearerToken: String?,
        mode: ExecutionMode,
        explicitLiveConfirmation: Boolean = false
    ): Result<HealthResponseDto> = safeCall {
        val response = buildApi(baseUrl).switchMode(
            buildAuthHeader(baseUrl, bearerToken),
            ModeSwitchRequestDto(
                mode = mode.name,
                explicit_live_confirmation = explicitLiveConfirmation
            )
        )
        if (response.isSuccessful && response.body() != null) {
            response.body()!!
        } else {
            throw IllegalStateException("Mode switch rejected HTTP ${response.code()}")
        }
    }

    suspend fun submitOrder(
        baseUrl: String,
        bearerToken: String?,
        request: OrderSubmitRequestDto
    ): Result<OrderSubmitResponseDto> = safeCall {
        val response = buildApi(baseUrl).submitOrder(buildAuthHeader(baseUrl, bearerToken), request)
        if (response.isSuccessful && response.body() != null) {
            response.body()!!
        } else {
            val detail = SecretRedactor.redact(response.errorBody()?.string()?.take(240), bearerToken)
            throw IllegalStateException(
                if (detail.isNotBlank()) "Order rejected HTTP ${response.code()}: $detail"
                else "Order rejected HTTP ${response.code()}"
            )
        }
    }

    suspend fun fetchBackendOrders(
        baseUrl: String,
        bearerToken: String?,
        limit: Int = 50
    ): Result<List<BackendOrderSummary>> = safeCall {
        val response = buildApi(baseUrl).listOrders(buildAuthHeader(baseUrl, bearerToken), limit)
        if (response.isSuccessful && response.body() != null) {
            response.body()!!.map { it.toDomain() }
        } else {
            throw IllegalStateException("Orders HTTP ${response.code()}")
        }
    }

    suspend fun fetchOrderLifecycleEvents(
        baseUrl: String,
        bearerToken: String?,
        orderId: String
    ): Result<List<OrderLifecycleEvent>> = safeCall {
        val response = buildApi(baseUrl).getOrderLifecycleEvents(buildAuthHeader(baseUrl, bearerToken), orderId)
        if (response.isSuccessful && response.body() != null) {
            response.body()!!.map { it.toDomain() }
        } else {
            throw IllegalStateException("Order events HTTP ${response.code()}")
        }
    }

    suspend fun reconcileOrders(
        baseUrl: String,
        bearerToken: String?,
        orderId: String? = null
    ): Result<ReconcileSummary> = safeCall {
        val api = buildApi(baseUrl)
        val auth = buildAuthHeader(baseUrl, bearerToken)
        val response = if (orderId.isNullOrBlank()) {
            api.reconcileAllOrders(auth)
        } else {
            api.reconcileSingleOrder(auth, orderId)
        }
        if (response.isSuccessful && response.body() != null) {
            response.body()!!.toDomain()
        } else {
            throw IllegalStateException("Reconcile HTTP ${response.code()}")
        }
    }

    suspend fun fetchMlModels(
        baseUrl: String,
        bearerToken: String?,
        instrument: String? = null
    ): Result<List<MlModelSummary>> = safeCall {
        val auth = buildAuthHeader(baseUrl, bearerToken)
        val api = buildApi(baseUrl)
        val activeId = if (!instrument.isNullOrBlank()) {
            val activeRes = api.getActiveMlModel(auth, instrument, "1m")
            if (activeRes.isSuccessful) activeRes.body()?.model_id else null
        } else null
        val listRes = api.listMlModels(auth, instrument = instrument, limit = 25)
        if (listRes.isSuccessful && listRes.body() != null) {
            listRes.body()!!.map { it.toDomain(activeId) }
        } else {
            throw IllegalStateException("ML models HTTP ${listRes.code()}")
        }
    }

    suspend fun trainMlModel(
        baseUrl: String,
        bearerToken: String?,
        instrument: String,
        algorithm: String = "logistic_regression"
    ): Result<MlModelSummary> = safeCall {
        val response = buildApi(baseUrl).trainMlModel(
            buildAuthHeader(baseUrl, bearerToken),
            TrainModelRequestDto(
                instrument = instrument,
                timeframe = "1m",
                algorithm = algorithm,
                total_bars = 360
            )
        )
        if (response.isSuccessful && response.body() != null) {
            response.body()!!.toDomain()
        } else {
            throw IllegalStateException("ML train HTTP ${response.code()}")
        }
    }

    suspend fun promoteMlModel(
        baseUrl: String,
        bearerToken: String?,
        modelId: String
    ): Result<MlModelSummary> = safeCall {
        val response = buildApi(baseUrl).promoteMlModel(
            buildAuthHeader(baseUrl, bearerToken),
            modelId,
            PromoteModelRequestDto(owner_confirmed = true)
        )
        if (response.isSuccessful && response.body() != null) {
            response.body()!!.toDomain(activeModelId = modelId)
        } else {
            throw IllegalStateException("ML promote HTTP ${response.code()}")
        }
    }

    suspend fun checkMlModelDrift(
        baseUrl: String,
        bearerToken: String?,
        modelId: String
    ): Result<MlDriftReport> = safeCall {
        val response = buildApi(baseUrl).checkModelDrift(buildAuthHeader(baseUrl, bearerToken), modelId)
        if (response.isSuccessful && response.body() != null) {
            response.body()!!.toDomain()
        } else {
            throw IllegalStateException("ML drift-check HTTP ${response.code()}")
        }
    }

    suspend fun rollbackMlModel(
        baseUrl: String,
        bearerToken: String?,
        targetModelId: String,
        reason: String? = null
    ): Result<MlModelSummary> = safeCall {
        val response = buildApi(baseUrl).rollbackMlModel(
            buildAuthHeader(baseUrl, bearerToken),
            targetModelId,
            RollbackModelRequestDto(owner_confirmed = true, reason = reason)
        )
        if (response.isSuccessful && response.body() != null) {
            response.body()!!.toDomain(activeModelId = targetModelId)
        } else {
            val detail = SecretRedactor.redact(response.errorBody()?.string()?.take(200), bearerToken)
            throw IllegalStateException(
                if (detail.isNotBlank()) "ML rollback HTTP ${response.code()}: $detail"
                else "ML rollback HTTP ${response.code()}"
            )
        }
    }

    suspend fun fetchAirQuality(
        baseUrl: String,
        bearerToken: String?,
        city: String = "London",
        state: String = "London",
        country: String = "United Kingdom"
    ): Result<IQAirReport> = safeCall {
        val response = buildApi(baseUrl).getAirQuality(
            buildAuthHeader(baseUrl, bearerToken),
            city,
            state,
            country
        )
        if (response.isSuccessful && response.body() != null) {
            response.body()!!.toDomain()
        } else {
            throw IllegalStateException("IQAir HTTP ${response.code()}")
        }
    }

    suspend fun fetchStrategyModules(
        baseUrl: String,
        bearerToken: String?,
        instrument: String,
        timeframe: String,
        userId: String = ""
    ): Result<StrategySelectionReport> = safeCall {
        val response = buildApi(baseUrl).listStrategies(buildAuthHeader(baseUrl, bearerToken), instrument, timeframe)
        if (response.isSuccessful && response.body() != null) {
            response.body()!!.toDomain(userId)
        } else {
            throw IllegalStateException("Strategies HTTP ${response.code()}")
        }
    }

    suspend fun selectStrategyModule(
        baseUrl: String,
        bearerToken: String?,
        strategyId: String?,
        autoSelect: Boolean,
        instrument: String,
        timeframe: String,
        userId: String = ""
    ): Result<StrategySelectionReport> = safeCall {
        val response = buildApi(baseUrl).selectStrategy(
            buildAuthHeader(baseUrl, bearerToken),
            SelectStrategyRequestDto(
                strategy_id = strategyId,
                auto_select = autoSelect,
                instrument = instrument,
                timeframe = timeframe
            )
        )
        if (response.isSuccessful && response.body() != null) {
            response.body()!!.toDomain(userId)
        } else {
            throw IllegalStateException("Strategy select HTTP ${response.code()}")
        }
    }

    fun parseTradingPerformanceJson(rawJson: String): TradingPerformanceResponseDto? = try {
        performanceAdapter.fromJson(rawJson)
    } catch (_: Exception) {
        null
    }

    fun parseBacktestResponseJson(rawJson: String): BacktestRunResponseDto? = try {
        backtestAdapter.fromJson(rawJson)
    } catch (_: Exception) {
        null
    }

    fun parseSystemDiagnosticsJson(rawJson: String): SystemDiagnosticsResponseDto? = try {
        diagnosticsAdapter.fromJson(rawJson)
    } catch (_: Exception) {
        null
    }

    fun parseBrokerDryRunJson(rawJson: String): BrokerDryRunResponseDto? = try {
        dryRunAdapter.fromJson(rawJson)
    } catch (_: Exception) {
        null
    }

    suspend fun fetchTradingPerformance(
        baseUrl: String,
        bearerToken: String?,
        mode: String = "SIMULATION"
    ): Result<PerformanceAnalyticsReport> = safeCall {
        val response = buildApi(baseUrl).getTradingPerformance(buildAuthHeader(baseUrl, bearerToken), mode)
        if (response.isSuccessful && response.body() != null) {
            response.body()!!.toDomain()
        } else {
            throw IllegalStateException("Performance HTTP ${response.code()}")
        }
    }

    suspend fun runBacktest(
        baseUrl: String,
        bearerToken: String?,
        instrument: String,
        timeframe: String,
        strategyId: String,
        stakeAmount: Double = 25.0,
        lookbackBars: Int = 180
    ): Result<BacktestReport> = safeCall {
        val response = buildApi(baseUrl).runBacktest(
            buildAuthHeader(baseUrl, bearerToken),
            BacktestRunRequestDto(
                instrument = instrument,
                timeframe = timeframe,
                strategy_id = strategyId,
                stake_amount = stakeAmount,
                lookback_bars = lookbackBars
            )
        )
        if (response.isSuccessful && response.body() != null) {
            response.body()!!.toDomain()
        } else {
            throw IllegalStateException("Backtest HTTP ${response.code()}")
        }
    }

    suspend fun fetchLiveReadiness(
        baseUrl: String,
        bearerToken: String?
    ): Result<LiveReadinessReport> = safeCall {
        val response = buildApi(baseUrl).getLiveReadiness(buildAuthHeader(baseUrl, bearerToken))
        if (response.isSuccessful && response.body() != null) {
            response.body()!!.toDomain()
        } else {
            throw IllegalStateException("Live readiness HTTP ${response.code()}")
        }
    }

    suspend fun fetchSystemDiagnostics(
        baseUrl: String,
        bearerToken: String?,
        instrument: String = "EUR/USD",
        timeframe: String = "1m"
    ): Result<SystemDiagnosticsReport> = safeCall {
        val response = buildApi(baseUrl).getSystemDiagnostics(buildAuthHeader(baseUrl, bearerToken), instrument, timeframe)
        if (response.isSuccessful && response.body() != null) {
            response.body()!!.toDomain()
        } else {
            throw IllegalStateException("Diagnostics HTTP ${response.code()}")
        }
    }

    suspend fun runBrokerDryRun(
        baseUrl: String,
        bearerToken: String?,
        instrument: String = "EUR/USD"
    ): Result<BrokerDryRunReport> = safeCall {
        val response = buildApi(baseUrl).runBrokerDryRun(
            buildAuthHeader(baseUrl, bearerToken),
            BrokerDryRunRequestDto(instrument = instrument)
        )
        if (response.isSuccessful && response.body() != null) {
            response.body()!!.toDomain()
        } else {
            throw IllegalStateException("Broker dry-run HTTP ${response.code()}")
        }
    }

    fun parsePracticeSessionJson(rawJson: String): PracticeSessionResponseDto? = try {
        practiceSessionAdapter.fromJson(rawJson)
    } catch (_: Exception) {
        null
    }

    suspend fun loginPracticeAccount(
        baseUrl: String,
        bearerToken: String?,
        email: String,
        password: String,
        displayName: String = "Practice Trader",
        rememberSession: Boolean = true,
        otpCode: String? = null,
        twoFactorToken: String? = null,
        resetBalance: Double? = null
    ): Result<PracticeSessionState> {
        if (!isValidHttpUrl(baseUrl)) {
            return Result.failure(IllegalArgumentException("กรุณาระบุ FastAPI Backend URL ที่ถูกต้อง (http:// หรือ https://)"))
        }
        val hasSecret = !bearerToken.isNullOrBlank() || password.isNotBlank() || !otpCode.isNullOrBlank()
        if (!isSafeTokenTransport(baseUrl, hasSecret)) {
            return Result.failure(IllegalStateException("ไม่อนุญาตส่งข้อมูลลงชื่อเข้าใช้ผ่าน http:// ไปยังโฮสต์ภายนอก — กรุณาใช้ https://"))
        }
        return try {
            val response = buildApi(baseUrl).practiceLogin(
                buildAuthHeader(baseUrl, bearerToken),
                PracticeLoginRequestDto(
                    email = email.trim(),
                    password = password,
                    account_type = "PRACTICE",
                    otp_code = otpCode?.trim()?.takeIf { it.isNotBlank() },
                    two_factor_token = twoFactorToken?.trim()?.takeIf { it.isNotBlank() },
                    reset_balance = resetBalance
                )
            )
            if (response.isSuccessful && response.body() != null) {
                Result.success(
                    response.body()!!.toDomain(
                        rawEmail = email.trim(),
                        displayName = displayName,
                        rememberSession = rememberSession
                    )
                )
            } else {
                val detail = SecretRedactor.redact(
                    response.errorBody()?.string()?.take(200),
                    bearerToken,
                    password,
                    otpCode
                )
                Result.failure(
                    IllegalStateException(
                        if (detail.isNotBlank()) "Practice Sign-In HTTP ${response.code()}: $detail"
                        else "Practice Sign-In HTTP ${response.code()}"
                    )
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val safeError = SecretRedactor.redact(e.localizedMessage, bearerToken, password, otpCode)
                .ifBlank { "Practice login failed" }
            Result.failure(IllegalStateException(safeError))
        }
    }

    suspend fun fetchPracticeStatus(
        baseUrl: String,
        bearerToken: String?,
        rawEmail: String = "",
        displayName: String = "Practice Trader",
        rememberSession: Boolean = true
    ): Result<PracticeSessionState> = safeCall {
        val response = buildApi(baseUrl).getPracticeStatus(buildAuthHeader(baseUrl, bearerToken))
        if (response.isSuccessful && response.body() != null) {
            response.body()!!.toDomain(
                rawEmail = rawEmail,
                displayName = displayName,
                rememberSession = rememberSession
            )
        } else {
            throw IllegalStateException("Practice status HTTP ${response.code()}")
        }
    }

    suspend fun logoutPracticeAccount(
        baseUrl: String,
        bearerToken: String?
    ): Result<PracticeSessionState> = safeCall {
        val response = buildApi(baseUrl).practiceLogout(buildAuthHeader(baseUrl, bearerToken))
        if (response.isSuccessful && response.body() != null) {
            response.body()!!.toDomain()
        } else {
            throw IllegalStateException("Practice logout HTTP ${response.code()}")
        }
    }

    private suspend inline fun <T> safeCall(crossinline block: suspend () -> T): Result<T> {
        return try {
            Result.success(block())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun connectTickStream(
        wsUrl: String,
        bearerToken: String?,
        onOpen: () -> Unit = {},
        onTick: (WebSocketTickDto) -> Unit,
        onFailure: (String) -> Unit
    ) {
        disconnectTickStream()
        if (!isValidWsUrl(wsUrl)) return
        if (!isSafeTokenTransport(wsUrl, !bearerToken.isNullOrBlank())) {
            onFailure("Blocked cleartext WebSocket Bearer token (use wss:// for remote hosts)")
            return
        }
        val reqBuilder = Request.Builder().url(wsUrl.trim())
        if (!bearerToken.isNullOrBlank()) {
            reqBuilder.addHeader("Authorization", "Bearer ${bearerToken.trim()}")
        }
        activeWebSocket = httpClient.newWebSocket(reqBuilder.build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: OkResponse) {
                onOpen()
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                parseWebSocketTick(text)?.let(onTick)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: OkResponse?) {
                onFailure(SecretRedactor.redact(t.localizedMessage, bearerToken).ifBlank { "WebSocket connection lost" })
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (code != 1000) {
                    onFailure(SecretRedactor.redact(reason, bearerToken).ifBlank { "WebSocket closed ($code)" })
                }
            }
        })
    }

    fun connectSignalStream(
        wsUrl: String,
        bearerToken: String?,
        onOpen: () -> Unit = {},
        onSignal: (WebSocketSignalDto) -> Unit,
        onFailure: (String) -> Unit = {}
    ) {
        signalWebSocket?.close(1000, "Switching stream")
        signalWebSocket = null
        if (!isValidWsUrl(wsUrl)) return
        if (!isSafeTokenTransport(wsUrl, !bearerToken.isNullOrBlank())) {
            onFailure("Blocked cleartext Signal WS Bearer token (use wss://)")
            return
        }
        val reqBuilder = Request.Builder().url(wsUrl.trim())
        if (!bearerToken.isNullOrBlank()) {
            reqBuilder.addHeader("Authorization", "Bearer ${bearerToken.trim()}")
        }
        signalWebSocket = httpClient.newWebSocket(reqBuilder.build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: OkResponse) {
                onOpen()
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                parseWebSocketSignalJson(text)?.let(onSignal)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: OkResponse?) {
                onFailure(SecretRedactor.redact(t.localizedMessage, bearerToken).ifBlank { "Signal WebSocket lost" })
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (code != 1000) {
                    onFailure(SecretRedactor.redact(reason, bearerToken).ifBlank { "Signal WS closed ($code)" })
                }
            }
        })
    }

    fun connectSystemStream(
        wsUrl: String,
        bearerToken: String?,
        onOpen: () -> Unit = {},
        onSystem: (WebSocketSystemDto) -> Unit,
        onFailure: (String) -> Unit = {}
    ) {
        systemWebSocket?.close(1000, "Switching stream")
        systemWebSocket = null
        if (!isValidWsUrl(wsUrl)) return
        if (!isSafeTokenTransport(wsUrl, !bearerToken.isNullOrBlank())) {
            onFailure("Blocked cleartext System WS Bearer token (use wss://)")
            return
        }
        val reqBuilder = Request.Builder().url(wsUrl.trim())
        if (!bearerToken.isNullOrBlank()) {
            reqBuilder.addHeader("Authorization", "Bearer ${bearerToken.trim()}")
        }
        systemWebSocket = httpClient.newWebSocket(reqBuilder.build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: OkResponse) {
                onOpen()
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                parseWebSocketSystemJson(text)?.let(onSystem)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: OkResponse?) {
                onFailure(SecretRedactor.redact(t.localizedMessage, bearerToken).ifBlank { "System WebSocket lost" })
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (code != 1000) {
                    onFailure(SecretRedactor.redact(reason, bearerToken).ifBlank { "System WS closed ($code)" })
                }
            }
        })
    }

    fun disconnectTickStream() {
        activeWebSocket?.close(1000, "Client closing")
        activeWebSocket = null
        signalWebSocket?.close(1000, "Client closing")
        signalWebSocket = null
        systemWebSocket?.close(1000, "Client closing")
        systemWebSocket = null
    }
}
