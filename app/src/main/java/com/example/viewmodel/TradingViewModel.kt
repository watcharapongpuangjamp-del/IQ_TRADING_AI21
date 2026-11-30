package com.example.viewmodel

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.remote.BackendConnectorClient
import com.example.data.remote.BrokerAssetDto
import com.example.data.remote.BrokerAssetStatusDto
import com.example.data.remote.BrokerPayoutDto
import com.example.data.remote.BrokerTickDto
import com.example.data.remote.IqOptionAuthOutcome
import com.example.data.remote.IqOptionProtocolCodec
import com.example.data.remote.IqOptionDirectClient
import com.example.data.remote.IqOptionSettlement
import com.example.data.remote.MarketIntelligenceResponseDto
import com.example.data.remote.OrderSubmitRequestDto
import com.example.data.remote.ReplayEvaluationResponseDto
import com.example.data.remote.TelegramNotifier
import com.example.data.repository.LocalTradingRepository
import com.example.engine.LiveReadinessEvaluator
import com.example.engine.LocalBacktestEngine
import com.example.engine.LocalMlModelEngine
import com.example.engine.LocalStrategySelectorEngine
import com.example.engine.MarketSimulationEngine
import com.example.engine.MultiTimeframeLocalEngine
import com.example.engine.PerformanceAnalyticsEngine
import com.example.engine.RiskManagementEngine
import com.example.engine.SignalEngine
import com.example.engine.SystemDiagnosticsRunner
import com.example.engine.TechnicalAnalysisEngine
import com.example.model.BackendHealthState
import com.example.model.BackendOrderSummary
import com.example.model.BacktestReport
import com.example.model.BrokerDryRunReport
import com.example.model.Candle
import com.example.model.DailyPnLSummary
import com.example.model.DataQualitySummary
import com.example.model.DiagnosticCheckStatus
import com.example.model.DriftStatus
import com.example.model.ExecutionMode
import com.example.model.ExecutionStage
import com.example.model.IntegrationSettings
import com.example.model.LiveReadinessReport
import com.example.model.LocalDatabaseStats
import com.example.model.MarketRegime
import com.example.model.MlDriftReport
import com.example.model.MlModelOrigin
import com.example.model.MlModelSummary
import com.example.model.MultiTimeframeReport
import com.example.model.OrderLifecycleEvent
import com.example.model.OrderLifecycleState
import com.example.model.PerformanceAnalyticsReport
import com.example.model.PracticeConnectionMode
import com.example.model.PracticeSessionState
import com.example.model.ReplaySessionState
import com.example.model.RiskPolicy
import com.example.model.RiskValidationResult
import com.example.model.SUPPORTED_INSTRUMENTS
import com.example.model.SelectableMlModel
import com.example.model.SignalAnalysis
import com.example.model.StrategyConfig
import com.example.model.StrategySelectionReport
import com.example.model.StreamTransportMode
import com.example.model.SystemDiagnosticsReport
import com.example.model.TechnicalSnapshot
import com.example.model.Timeframe
import com.example.model.TradingInvestmentMode
import com.example.model.TradeDirection
import com.example.model.TradeRecord
import com.example.model.TradeStatus
import com.example.model.UserProfile
import com.example.model.WebSocketConnectionState
import com.example.security.SecretRedactor
import com.example.security.SecureCredentialVault
import com.example.ui.notifications.TradingNotificationHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

enum class TerminalLogLevel(val priority: Int, val label: String) {
    DEBUG(0, "DEBUG"),
    INFO(1, "INFO"),
    WARNING(2, "WARN"),
    ERROR(3, "ERROR")
}

data class TerminalLogEntry(
    val id: Long,
    val timestampMillis: Long,
    val level: TerminalLogLevel,
    val source: String,
    val message: String
)

sealed interface LocalUiState<out T> {
    data object Loading : LocalUiState<Nothing>
    data class Success<T>(val data: T) : LocalUiState<T>
    data class Error(val message: String) : LocalUiState<Nothing>
}

data class TerminalUiState(
    val selectedInstrument: String = "EUR/USD",
    val selectedTimeframe: Timeframe = Timeframe.M1,
    val tradingInvestmentMode: TradingInvestmentMode = TradingInvestmentMode.BINARY,
    val candles: List<Candle> = emptyList(),
    val technicalSnapshot: TechnicalSnapshot? = null,
    val signalAnalysis: SignalAnalysis? = null,
    val mtfReport: MultiTimeframeReport? = null,
    val dataQuality: DataQualitySummary? = null,
    val streamTransport: StreamTransportMode = StreamTransportMode.LOCAL_SIMULATION,
    val replayState: ReplaySessionState? = null,
    val isReplayBusy: Boolean = false,
    val riskValidation: RiskValidationResult = RiskValidationResult(true, "พร้อมตรวจสอบความเสี่ยง", 30, 250.0),
    val executionStage: ExecutionStage = ExecutionStage.IDLE,
    val lastOrderFeedback: String? = null,
    val isOrderInFlight: Boolean = false,
    val lastLossTimestampMillis: Long? = null,
    val unresolvedOrdersCount: Int = 0,
    val isReconciling: Boolean = false,
    val lastOrderCorrelationId: String? = null,
    val lastOrderLifecycleState: OrderLifecycleState? = null,
    val strategyReport: StrategySelectionReport? = null,
    val isStrategyBusy: Boolean = false,
    val autoSelectStrategy: Boolean = true,
    val pinnedStrategyId: String? = null,
    val wsState: WebSocketConnectionState = WebSocketConnectionState(),
    val activeModelDriftStatus: DriftStatus = DriftStatus.HEALTHY,
    val activeModelDriftScore: Double = 0.0,
    val activeModelDriftNotes: String = "",
    val cripsyAssets: List<BrokerAssetDto> = emptyList(),
    val cripsyAssetStatus: BrokerAssetStatusDto? = null,
    val cripsyPayout: BrokerPayoutDto? = null,
    val cripsyTicks: List<BrokerTickDto> = emptyList(),
    val cripsyMarketLoading: Boolean = false,
    val cripsyMarketError: String? = null,
    val cripsyMarketUpdatedAtMillis: Long? = null,
    val lastDriftReport: MlDriftReport? = null,
    val terminalLogs: List<TerminalLogEntry> = emptyList(),
    val terminalLogLevel: TerminalLogLevel = TerminalLogLevel.DEBUG
)

class TradingViewModel(
    private val localRepository: LocalTradingRepository,
    private val credentialVault: SecureCredentialVault,
    private val telegramNotifier: TelegramNotifier,
    private val backendClient: BackendConnectorClient,
    private val notificationHelper: TradingNotificationHelper,
    private val currentUserId: String = "local_trader",
    private val userDisplayName: String = "Local Trader",
    private val userEmail: String? = null,
    private val iqOptionClient: IqOptionDirectClient = IqOptionDirectClient()
) : ViewModel() {

    private data class PendingIqTradeMeta(
        val localTradeId: String,
        val brokerOrderId: String,
        val instrument: String,
        val direction: TradeDirection,
        val amount: Double,
        val entryPrice: Double,
        val expiresAtSec: Long
    )

    private val simEngine = MarketSimulationEngine()
    private val pendingIqTrades = ConcurrentHashMap<String, PendingIqTradeMeta>()
    private val iqSettlementWatchJobs = ConcurrentHashMap<String, Job>()
    private val _terminalState = MutableStateFlow(TerminalUiState())
    val terminalState: StateFlow<TerminalUiState> = _terminalState.asStateFlow()

    private val _backendHealth = MutableStateFlow(BackendHealthState())
    val backendHealth: StateFlow<BackendHealthState> = _backendHealth.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    private val _mlModels = MutableStateFlow<List<MlModelSummary>>(emptyList())
    val mlModels: StateFlow<List<MlModelSummary>> = _mlModels.asStateFlow()

    private val _activeMlModel = MutableStateFlow<MlModelSummary?>(null)
    val activeMlModel: StateFlow<MlModelSummary?> = _activeMlModel.asStateFlow()

    private val _isMlBusy = MutableStateFlow(false)
    val isMlBusy: StateFlow<Boolean> = _isMlBusy.asStateFlow()

    private val _backendOrders = MutableStateFlow<List<BackendOrderSummary>>(emptyList())
    val backendOrders: StateFlow<List<BackendOrderSummary>> = _backendOrders.asStateFlow()

    private val _selectedOrderEvents = MutableStateFlow<List<OrderLifecycleEvent>>(emptyList())
    val selectedOrderEvents: StateFlow<List<OrderLifecycleEvent>> = _selectedOrderEvents.asStateFlow()

    private val _livePracticeSession = MutableStateFlow<PracticeSessionState?>(null)
    val practiceSession: StateFlow<PracticeSessionState> =
        combine(credentialVault.practiceSessionFlow, _livePracticeSession) { persisted, live ->
            if (live == null) {
                persisted
            } else {
                live.copy(
                    hasSavedCredentials = live.hasSavedCredentials || persisted.hasSavedCredentials,
                    email = live.email.ifBlank { persisted.email },
                    emailMasked = live.emailMasked.ifBlank { persisted.emailMasked }
                )
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), PracticeSessionState())

    private val _isAuthBusy = MutableStateFlow(false)
    val isAuthBusy: StateFlow<Boolean> = _isAuthBusy.asStateFlow()

    private val _authError = MutableStateFlow<String?>(null)
    val authError: StateFlow<String?> = _authError.asStateFlow()

    val selectedMlModelId: StateFlow<String> = credentialVault.selectedMlModelIdFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), LocalMlModelEngine.MODEL_XGB_ENSEMBLE)

    val selectableMlModels: StateFlow<List<SelectableMlModel>> =
        combine(_mlModels, selectedMlModelId) { remoteModels, selectedId ->
            LocalMlModelEngine.buildSelectableCatalog(remoteModels, selectedId)
        }.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5000L),
            LocalMlModelEngine.buildSelectableCatalog(emptyList(), LocalMlModelEngine.MODEL_XGB_ENSEMBLE)
        )

    val integrationSettings: StateFlow<IntegrationSettings> = credentialVault.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), IntegrationSettings())

    val databaseStats: StateFlow<LocalDatabaseStats> = localRepository.observeDatabaseStats(currentUserId)
        .catch { emit(LocalDatabaseStats()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), LocalDatabaseStats())

    val profileState: StateFlow<LocalUiState<UserProfile?>> =
        localRepository.observeUserProfile(currentUserId)
            .map<UserProfile?, LocalUiState<UserProfile?>> { LocalUiState.Success(it) }
            .catch { emit(LocalUiState.Error(unwrapSqlError(it, "โหลดข้อมูลโปรไฟล์ SQLite ไม่สำเร็จ"))) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), LocalUiState.Loading)

    val strategiesState: StateFlow<LocalUiState<List<StrategyConfig>>> =
        localRepository.observeStrategies(currentUserId)
            .map<List<StrategyConfig>, LocalUiState<List<StrategyConfig>>> { LocalUiState.Success(it) }
            .catch { emit(LocalUiState.Error(unwrapSqlError(it, "โหลดกลยุทธ์จาก SQLite ไม่สำเร็จ"))) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), LocalUiState.Loading)

    val riskPolicyState: StateFlow<LocalUiState<RiskPolicy?>> =
        localRepository.observeRiskPolicy(currentUserId)
            .map<RiskPolicy?, LocalUiState<RiskPolicy?>> { LocalUiState.Success(it) }
            .catch { emit(LocalUiState.Error(unwrapSqlError(it, "โหลดนโยบายความเสี่ยง SQLite ไม่สำเร็จ"))) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), LocalUiState.Loading)

    val tradesState: StateFlow<LocalUiState<List<TradeRecord>>> =
        localRepository.observeTrades(currentUserId)
            .map<List<TradeRecord>, LocalUiState<List<TradeRecord>>> { LocalUiState.Success(it) }
            .catch { emit(LocalUiState.Error(unwrapSqlError(it, "โหลดประวัติการเทรด SQLite ไม่สำเร็จ"))) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), LocalUiState.Loading)

    val dailySummariesState: StateFlow<LocalUiState<List<DailyPnLSummary>>> =
        localRepository.observeDailySummaries(currentUserId)
            .map<List<DailyPnLSummary>, LocalUiState<List<DailyPnLSummary>>> { LocalUiState.Success(it) }
            .catch { emit(LocalUiState.Error(unwrapSqlError(it, "โหลดสรุปผลรายวัน SQLite ไม่สำเร็จ"))) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), LocalUiState.Loading)

    private val _analyticsModeFilter = MutableStateFlow("SIMULATION")
    val analyticsModeFilter: StateFlow<String> = _analyticsModeFilter.asStateFlow()

    val performanceReport: StateFlow<PerformanceAnalyticsReport> =
        combine(tradesState, _analyticsModeFilter) { state, filter ->
            val settledOrAll = (state as? LocalUiState.Success)?.data.orEmpty()
            PerformanceAnalyticsEngine.buildReport(settledOrAll, filter)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), PerformanceAnalyticsReport())

    private val _backtestReport = MutableStateFlow<BacktestReport?>(null)
    val backtestReport: StateFlow<BacktestReport?> = _backtestReport.asStateFlow()

    private val _isBacktestBusy = MutableStateFlow(false)
    val isBacktestBusy: StateFlow<Boolean> = _isBacktestBusy.asStateFlow()

    private val _diagnosticsReport = MutableStateFlow<SystemDiagnosticsReport?>(null)
    val diagnosticsReport: StateFlow<SystemDiagnosticsReport?> = _diagnosticsReport.asStateFlow()

    private val _isDiagnosticsBusy = MutableStateFlow(false)
    val isDiagnosticsBusy: StateFlow<Boolean> = _isDiagnosticsBusy.asStateFlow()

    private val _brokerDryRunReport = MutableStateFlow<BrokerDryRunReport?>(null)
    val brokerDryRunReport: StateFlow<BrokerDryRunReport?> = _brokerDryRunReport.asStateFlow()

    private val _isDryRunBusy = MutableStateFlow(false)
    val isDryRunBusy: StateFlow<Boolean> = _isDryRunBusy.asStateFlow()

    val liveReadinessReport: StateFlow<LiveReadinessReport> =
        combine(
            _backendHealth,
            riskPolicyState,
            integrationSettings,
            _terminalState,
            profileState
        ) { health, riskUi, settings, term, profUi ->
            val policy = (riskUi as? LocalUiState.Success)?.data ?: RiskPolicy(userId = currentUserId)
            val mode = ExecutionMode.safeValueOf((profUi as? LocalUiState.Success)?.data?.executionMode)
            val dq = term.dataQuality ?: DataQualitySummary(valid = false, reason = "รอข้อมูลแท่งเทียน")
            LiveReadinessEvaluator.evaluateLocal(
                backendHealth = health,
                riskPolicy = policy,
                settings = settings,
                dataQuality = dq,
                unresolvedOrdersCount = term.unresolvedOrdersCount,
                currentMode = mode,
                ownerConfirmed = mode == ExecutionMode.LIVE
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), LiveReadinessReport())

    private var marketFeedJob: Job? = null
    private var localReplayBuffer: List<Candle> = emptyList()
    private var wsTickCounter = 0
    private var autoCycleCounter = 0
    private var lastAutoTradeCandleTs = 0L

    init {
        viewModelScope.launch {
            localRepository.ensureUserBootstrap(currentUserId, userDisplayName, userEmail)
                .onFailure { _snackbarMessage.value = "เตรียมฐานข้อมูล SQLite เริ่มต้นไม่สำเร็จ: ${it.localizedMessage}" }

            localRepository.loadPendingIqPracticeOrders(currentUserId)
                .onSuccess { savedOrders ->
                    savedOrders.forEach { saved ->
                        val meta = PendingIqTradeMeta(
                            localTradeId = saved.localTradeId,
                            brokerOrderId = saved.brokerOrderId,
                            instrument = saved.instrument,
                            direction = TradeDirection.safeValueOf(saved.direction),
                            amount = saved.amount,
                            entryPrice = saved.entryPrice,
                            expiresAtSec = saved.expiresAtSec
                        )
                        pendingIqTrades[saved.localTradeId] = meta
                    }
                    _terminalState.update {
                        it.copy(
                            unresolvedOrdersCount = pendingIqTrades.size,
                            lastOrderLifecycleState = if (pendingIqTrades.isNotEmpty()) OrderLifecycleState.UNKNOWN else it.lastOrderLifecycleState,
                            lastOrderFeedback = if (pendingIqTrades.isNotEmpty()) "กู้คืนออเดอร์ IQ Option Practice ที่ยังไม่ทราบผล ${pendingIqTrades.size} รายการ — ต้อง Reconcile กับ Broker ก่อนดำเนินการต่อ" else it.lastOrderFeedback
                        )
                    }
                    if (savedOrders.isNotEmpty()) {
                        appendTerminalLog(TerminalLogLevel.WARNING, "PENDING_RECOVERY", "Restored ${savedOrders.size} unresolved IQ Option Practice orders from local SQLite; no new order was submitted")
                        resumePendingIqSettlementWatchers()
                    }
                }
                .onFailure {
                    appendTerminalLog(TerminalLogLevel.ERROR, "PENDING_RECOVERY", "Unable to restore pending orders from SQLite: ${it.localizedMessage}")
                }

            val savedSession = runCatching { credentialVault.practiceSessionFlow.first() }.getOrNull()
            if (savedSession != null && savedSession.isAuthenticated && savedSession.rememberSession) {
                when (savedSession.connectionMode) {
                    PracticeConnectionMode.HYBRID_BACKEND -> {
                        val baseUrl = credentialVault.settingsFlow.first().backendBaseUrl
                        val token = credentialVault.getBackendToken()
                        if (backendClient.isValidHttpUrl(baseUrl)) {
                            backendClient.fetchPracticeStatus(
                                baseUrl = baseUrl,
                                bearerToken = token,
                                rawEmail = savedSession.email,
                                displayName = savedSession.displayName,
                                rememberSession = true
                            ).onSuccess { refreshed ->
                                _livePracticeSession.value = refreshed.copy(
                                    isAuthenticated = true,
                                    hasSavedCredentials = true
                                )
                                if (refreshed.connected) {
                                    localRepository.updateUserBalanceAndMode(
                                        userId = currentUserId,
                                        newBalance = refreshed.practiceBalance,
                                        mode = ExecutionMode.SIMULATION,
                                        markSavedTimestamp = false
                                    )
                                }
                            }
                        }
                    }
                    PracticeConnectionMode.IQ_OPTION_DIRECT -> {
                        val savedSsid = credentialVault.getIqOptionSsid()
                        val savedPass = credentialVault.getPracticePassword()
                        if (!savedSsid.isNullOrBlank() || (!savedPass.isNullOrBlank() && savedSession.email.isNotBlank())) {
                            when (val outcome = iqOptionClient.reconnectWithSavedCredentials(savedSsid, savedSession.email, savedPass)) {
                                is IqOptionAuthOutcome.Success -> {
                                    val statusMsg = "เชื่อมต่อ IQ Option Practice จริงแล้ว (Balance ID #${outcome.balanceInfo.balanceId})"
                                    credentialVault.savePracticeSession(
                                        authenticated = true,
                                        email = savedSession.email,
                                        password = savedPass,
                                        displayName = savedSession.displayName,
                                        connectionMode = PracticeConnectionMode.IQ_OPTION_DIRECT,
                                        rememberSession = true,
                                        connectorName = "IQ Option Practice (Real)",
                                        sessionId = outcome.sessionId,
                                        balance = outcome.balanceInfo.amount,
                                        statusDetail = statusMsg,
                                        balanceId = outcome.balanceInfo.balanceId,
                                        currency = outcome.balanceInfo.currency,
                                        iqSsid = outcome.ssid
                                    )
                                    localRepository.updateUserBalanceAndMode(
                                        userId = currentUserId,
                                        newBalance = outcome.balanceInfo.amount,
                                        mode = ExecutionMode.SIMULATION,
                                        markSavedTimestamp = true
                                    )
                                    _livePracticeSession.value = savedSession.copy(
                                        isAuthenticated = savedSession.isAuthenticated,
                                        connected = true,
                                        connectorName = "IQ Option Practice (Real)",
                                        practiceBalance = outcome.balanceInfo.amount,
                                        practiceBalanceId = outcome.balanceInfo.balanceId,
                                        currency = outcome.balanceInfo.currency,
                                        latencyMs = outcome.latencyMs,
                                        sessionId = outcome.sessionId,
                                        statusDetail = statusMsg,
                                        isRealBrokerSession = true
                                    )
                                    resumePendingIqSettlementWatchers()
                                    startMarketStream()
                                }
                                is IqOptionAuthOutcome.RequiresTwoFactor -> {
                                    _livePracticeSession.value = savedSession.copy(
                                        isAuthenticated = false,
                                        connected = false,
                                        requiresTwoFactor = true,
                                        twoFactorToken = outcome.twoFactorToken,
                                        twoFactorMethod = outcome.method,
                                        statusDetail = outcome.detail
                                    )
                                }
                                is IqOptionAuthOutcome.Error -> {
                                    _livePracticeSession.value = savedSession.copy(
                                        connected = false,
                                        statusDetail = outcome.message,
                                        isRealBrokerSession = false
                                    )
                                }
                            }
                        }
                    }
                    PracticeConnectionMode.STANDALONE_ON_DEVICE -> Unit
                }
            }
        }
        startMarketStream()
    }

    fun clearSnackbar() {
        _snackbarMessage.value = null
    }

    fun notifyMessage(message: String) {
        _snackbarMessage.value = message
    }

    fun refreshCripsyMarketData() {
        appendTerminalLog(TerminalLogLevel.INFO, "MARKET", "Refreshing Cripsy market snapshot")
        viewModelScope.launch {
            val health = _backendHealth.value
            if (!health.connected || !health.connectorName.contains("cripsy", ignoreCase = true)) {
                _terminalState.update { it.copy(cripsyMarketError = "Cripsy Practice connector is not connected.") }
                return@launch
            }
            val settings = integrationSettings.value
            if (!backendClient.isValidHttpUrl(settings.backendBaseUrl)) return@launch
            val token = credentialVault.getBackendToken()
            val instrument = _terminalState.value.selectedInstrument
            val expiry = IqOptionProtocolCodec.BINARY_CONTRACT_EXPIRY_SECONDS
            _terminalState.update {
                it.copy(
                    cripsyMarketLoading = true,
                    cripsyMarketError = null,
                    cripsyAssetStatus = null,
                    cripsyPayout = null,
                    cripsyTicks = emptyList()
                )
            }
            try {
                val assetsResult = backendClient.fetchBrokerAssets(settings.backendBaseUrl, token)
                val assets = assetsResult.getOrElse { throw it }
                if (assets.isEmpty()) throw IllegalStateException("Broker returned an empty asset catalog.")
                val selectedIsBrokerAsset = assets.any { it.symbol == instrument }
                if (!selectedIsBrokerAsset) {
                    _terminalState.update {
                        it.copy(
                            cripsyAssets = assets,
                            cripsyMarketLoading = false,
                            cripsyAssetStatus = null,
                            cripsyPayout = null,
                            cripsyTicks = emptyList(),
                            cripsyMarketError = "Selected symbol is not in Broker catalog. Select a native symbol to load live broker data."
                        )
                    }
                    return@launch
                }
                val status = backendClient.fetchBrokerAssetStatus(settings.backendBaseUrl, token, instrument).getOrNull()
                val payout = backendClient.fetchBrokerPayout(settings.backendBaseUrl, token, instrument, expiry).getOrNull()
                val ticks = backendClient.fetchBrokerTicks(settings.backendBaseUrl, token, instrument, 1.0).getOrNull().orEmpty()
                _terminalState.update {
                    it.copy(
                        cripsyAssets = assets,
                        cripsyAssetStatus = status,
                        cripsyPayout = payout,
                        cripsyTicks = ticks,
                        cripsyMarketLoading = false,
                        cripsyMarketError = null,
                        cripsyMarketUpdatedAtMillis = System.currentTimeMillis()
                    )
                }
                appendTerminalLog(
                    TerminalLogLevel.INFO,
                    "MARKET",
                    "Cripsy snapshot updated: ${assets.size} assets; ${status?.status ?: "status unavailable"}; ${ticks.size} ticks"
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val message = error.localizedMessage ?: "Cripsy market data request failed."
                _terminalState.update {
                    it.copy(cripsyMarketLoading = false, cripsyMarketError = message)
                }
                appendTerminalLog(TerminalLogLevel.ERROR, "MARKET", "Cripsy refresh failed: $message")
            }
        }
    }

    fun selectInstrument(symbol: String) {
        _terminalState.update {
            it.copy(
                selectedInstrument = symbol,
                candles = emptyList(),
                replayState = null,
                executionStage = ExecutionStage.IDLE,
                lastOrderFeedback = null
            )
        }
        viewModelScope.launch {
            val current = activeStrategy()
            if (current.instrument != symbol) {
                localRepository.saveStrategy(current.copy(instrument = symbol))
            }
        }
        startMarketStream()
        if (_backendHealth.value.connectorName.contains("cripsy", ignoreCase = true)) refreshCripsyMarketData()
    }

    fun selectTimeframe(timeframe: Timeframe) {
        _terminalState.update {
            it.copy(
                selectedTimeframe = timeframe,
                candles = emptyList(),
                replayState = null,
                executionStage = ExecutionStage.IDLE,
                lastOrderFeedback = null
            )
        }
        viewModelScope.launch {
            val current = activeStrategy()
            val binaryContractExpiry = IqOptionProtocolCodec.BINARY_CONTRACT_EXPIRY_SECONDS
            if (current.timeframe != timeframe.code || current.expirySeconds != binaryContractExpiry) {
                localRepository.saveStrategy(
                    current.copy(
                        timeframe = timeframe.code,
                        // Persist chart timeframe separately from the Binary contract expiry.
                        expirySeconds = binaryContractExpiry
                    )
                )
            }
        }
        startMarketStream()
        if (_backendHealth.value.connectorName.contains("cripsy", ignoreCase = true)) refreshCripsyMarketData()
    }

    fun selectTradingInvestmentMode(mode: TradingInvestmentMode) {
        if (mode != TradingInvestmentMode.BINARY) {
            _terminalState.update { it.copy(tradingInvestmentMode = TradingInvestmentMode.BINARY) }
            _snackbarMessage.value = "ขณะนี้เปิดเฉพาะ Classic Binary; โหมดอื่นจะพัฒนาภายหลัง"
            return
        }
        _terminalState.update { it.copy(tradingInvestmentMode = TradingInvestmentMode.BINARY) }
        viewModelScope.launch {
            val current = activeStrategy()
            localRepository.saveStrategy(
                current.copy(expirySeconds = IqOptionProtocolCodec.BINARY_CONTRACT_EXPIRY_SECONDS)
            )
        }
    }

    private fun startMarketStream() {
        marketFeedJob?.cancel()
        backendClient.disconnectTickStream()

        marketFeedJob = viewModelScope.launch {
            val instrument = _terminalState.value.selectedInstrument
            val tf = _terminalState.value.selectedTimeframe
            val settings = integrationSettings.value
            val token = credentialVault.getBackendToken()
            val currentSession = practiceSession.value

            if (currentSession.connectionMode == PracticeConnectionMode.IQ_OPTION_DIRECT &&
                currentSession.isAuthenticated
            ) {
                if (!iqOptionClient.isConnected) {
                    val reconn = iqOptionClient.reconnectWithSavedCredentials(
                        savedSsid = credentialVault.getIqOptionSsid(),
                        email = currentSession.email,
                        savedPassword = credentialVault.getPracticePassword()
                    )
                    if (reconn is IqOptionAuthOutcome.Success) {
                        resumePendingIqSettlementWatchers()
                        localRepository.updateUserBalanceAndMode(
                            userId = currentUserId,
                            newBalance = reconn.balanceInfo.amount,
                            mode = ExecutionMode.SIMULATION,
                            markSavedTimestamp = true
                        )
                        _livePracticeSession.update { s ->
                            (s ?: currentSession).copy(
                                connected = true,
                                practiceBalance = reconn.balanceInfo.amount,
                                practiceBalanceId = reconn.balanceInfo.balanceId,
                                currency = reconn.balanceInfo.currency,
                                latencyMs = reconn.latencyMs,
                                sessionId = reconn.sessionId,
                                isRealBrokerSession = true,
                                statusDetail = "เชื่อมต่อ IQ Option Practice สำเร็จ (#${reconn.balanceInfo.balanceId})"
                            )
                        }
                    }
                }
            }

            if (currentSession.connectionMode == PracticeConnectionMode.IQ_OPTION_DIRECT &&
                currentSession.isAuthenticated &&
                iqOptionClient.isConnected
            ) {
                resumePendingIqSettlementWatchers()
                val iqCandlesRes = iqOptionClient.fetchCandles(instrument, tf.defaultExpirySec, 120)
                if (iqCandlesRes.isSuccess) {
                    val iqCandles = iqCandlesRes.getOrThrow()
                    if (iqCandles.size >= 20) {
                        val activeLabel = iqOptionClient.resolvedActiveLabel(instrument)
                        localRepository.cacheCandles(instrument, tf.code, iqCandles)
                        applyAnalysis(iqCandles, StreamTransportMode.IQ_OPTION_WS, null)
                        _livePracticeSession.update {
                            it?.copy(
                                connected = true,
                                marketPrice = iqCandles.last().close,
                                isRealBrokerSession = true,
                                statusDetail = "IQ Option WS เชื่อมต่อตลาด $activeLabel แล้ว"
                            )
                        }
                        _terminalState.update {
                            it.copy(
                                wsState = WebSocketConnectionState(
                                    marketConnected = true,
                                    signalConnected = false,
                                    systemConnected = false,
                                    reconnectAttempt = 0,
                                    isFallbackPolling = false,
                                    lastError = null
                                )
                            )
                        }
                        iqOptionClient.subscribeLiveCandles(
                            instrument = instrument,
                            timeframeSec = tf.defaultExpirySec,
                            onCandle = { incoming ->
                                if (_terminalState.value.replayState?.active == true) return@subscribeLiveCandles
                                val updated = mergeCandleTick(_terminalState.value.candles, incoming)
                                viewModelScope.launch {
                                    applyAnalysis(updated, StreamTransportMode.IQ_OPTION_WS, null)
                                    _livePracticeSession.update { s -> s?.copy(marketPrice = incoming.close) }
                                    maybeRunAutoTradeCycle()
                                }
                            },
                            onDisconnected = { reason ->
                                _terminalState.update {
                                    it.copy(
                                        wsState = it.wsState.copy(
                                            marketConnected = false,
                                            lastError = reason
                                        )
                                    )
                                }
                                _livePracticeSession.update { s ->
                                    s?.copy(
                                        connected = false,
                                        statusDetail = "IQ Option WS ขาดการเชื่อมต่อ: $reason"
                                    )
                                }
                            }
                        )
                        return@launch
                    }
                } else {
                    val err = iqCandlesRes.exceptionOrNull()?.localizedMessage ?: "ไม่สามารถดึงกราฟจาก IQ Option ได้"
                    _terminalState.update {
                        it.copy(wsState = it.wsState.copy(marketConnected = false, lastError = err))
                    }
                    _snackbarMessage.value = "ดึงกราฟ IQ Option ไม่สำเร็จ: $err"
                }
            }

            var candles = simEngine.generateInitialCandles(instrument, tf.defaultExpirySec, 120)
            var transport = StreamTransportMode.LOCAL_SIMULATION
            var remoteIntel: MarketIntelligenceResponseDto? = null
            var isCripsyMarket = false

            if (backendClient.isValidHttpUrl(settings.backendBaseUrl)) {
                val health = backendClient.checkHealth(settings.backendBaseUrl, token)
                _backendHealth.value = health
                if (health.connected) {
                    transport = StreamTransportMode.FASTAPI_REST
                    isCripsyMarket = health.connectorName.contains("cripsy", ignoreCase = true)
                    if (isCripsyMarket) {
                        // Never seed a Cripsy session with generated simulation candles.
                        candles = emptyList()
                        refreshCripsyMarketData()
                    }
                    if (health.connectorName.contains("cripsy", ignoreCase = true) &&
                        "REAL_TIME_BALANCE" in health.supportedCapabilities
                    ) {
                        backendClient.fetchPracticeBalance(settings.backendBaseUrl, token)
                            .onSuccess { snapshot ->
                                if (snapshot.connected && snapshot.account_type.equals("PRACTICE", ignoreCase = true)) {
                                    val currentSession = _livePracticeSession.value ?: practiceSession.value
                                    _livePracticeSession.value = currentSession.copy(
                                        isAuthenticated = true,
                                        connected = true,
                                        accountType = "PRACTICE",
                                        connectorName = health.connectorName,
                                        practiceBalance = snapshot.balance,
                                        practiceBalanceId = snapshot.balance_id,
                                        currency = snapshot.currency,
                                        isRealBrokerSession = true,
                                        statusDetail = "Cripsy Practice เชื่อมต่อแล้ว • Balance ID #${snapshot.balance_id}"
                                    )
                                }
                            }
                            .onFailure { error ->
                                _livePracticeSession.update { session ->
                                    session?.copy(
                                        connected = false,
                                        statusDetail = "อ่านยอด Practice จาก Cripsy ไม่สำเร็จ: ${error.localizedMessage ?: "unknown error"}"
                                    )
                                }
                            }
                    }
                    if (isCripsyMarket) {
                        // Read directly from the active broker connector; do not reuse
                        // cached history that may have originated from Simulation.
                        backendClient.fetchCandles(settings.backendBaseUrl, token, instrument, tf.code, 120)
                            .getOrNull()?.takeIf { it.size >= 25 }?.let { candles = it }
                    } else {
                        backendClient.fetchCandleHistory(settings.backendBaseUrl, token, instrument, tf.code, 120)
                            .getOrNull()?.takeIf { it.size >= 25 }?.let { candles = it }
                    }
                    remoteIntel = backendClient.fetchMarketIntelligence(settings.backendBaseUrl, token, instrument).getOrNull()
                    refreshMlModelsInternal(settings.backendBaseUrl, token, instrument)
                    refreshBackendExecutionState(settings.backendBaseUrl, token)
                    backendClient.fetchStrategyModules(settings.backendBaseUrl, token, instrument, tf.code, currentUserId)
                        .onSuccess { report ->
                            _terminalState.update {
                                it.copy(
                                    strategyReport = report,
                                    autoSelectStrategy = report.autoSelected
                                )
                            }
                        }
                }
            }

            if (candles.isNotEmpty()) {
                localRepository.cacheCandles(instrument, tf.code, candles)
                applyAnalysis(candles, transport, remoteIntel)
            } else {
                _terminalState.update {
                    it.copy(
                        candles = emptyList(),
                        technicalSnapshot = null,
                        signalAnalysis = null,
                        dataQuality = DataQualitySummary(valid = false, reason = "รอ Tick/Candle จริงจาก Cripsy Practice")
                    )
                }
            }

            val wsUrl = backendClient.resolveWebSocketUrl(
                baseUrl = settings.backendBaseUrl,
                explicitWsUrl = settings.backendWsUrl,
                instrument = instrument,
                timeframe = tf.code
            )

            if (transport != StreamTransportMode.LOCAL_SIMULATION && wsUrl != null) {
                connectWebSocketWithFallback(
                    wsUrl = wsUrl,
                    baseUrl = settings.backendBaseUrl,
                    explicitWsUrl = settings.backendWsUrl,
                    token = token,
                    instrument = instrument,
                    tf = tf
                )
            } else {
                _terminalState.update {
                    it.copy(
                        wsState = WebSocketConnectionState(
                            marketConnected = false,
                            signalConnected = false,
                            systemConnected = false,
                            reconnectAttempt = 0,
                            isFallbackPolling = false
                        )
                    )
                }
                if (isCripsyMarket) {
                    _terminalState.update {
                        it.copy(
                            wsState = it.wsState.copy(
                                marketConnected = false,
                                lastError = "Cripsy Practice WebSocket URL is unavailable; synthetic market fallback is disabled."
                            ),
                            streamTransport = StreamTransportMode.FASTAPI_REST
                        )
                    }
                } else {
                    runLocalSimulationLoop()
                }
            }
        }
    }

    private suspend fun connectWebSocketWithFallback(
        wsUrl: String,
        baseUrl: String,
        explicitWsUrl: String,
        token: String?,
        instrument: String,
        tf: Timeframe
    ) {
        var wsFailed = false
        var reconnectAttempt = 0
        val signalWsUrl = backendClient.resolveChannelWsUrl(
            baseUrl = baseUrl,
            explicitWsUrl = explicitWsUrl,
            channelPath = "/ws/signals?instrument=$instrument&timeframe=${tf.code}"
        )
        val systemWsUrl = backendClient.resolveChannelWsUrl(
            baseUrl = baseUrl,
            explicitWsUrl = explicitWsUrl,
            channelPath = "/ws/system"
        )

        while (viewModelScope.isActive && reconnectAttempt <= 3) {
            wsFailed = false
            _terminalState.update {
                it.copy(
                    wsState = it.wsState.copy(
                        reconnectAttempt = reconnectAttempt,
                        isFallbackPolling = false
                    )
                )
            }

            backendClient.connectTickStream(
                wsUrl = wsUrl,
                bearerToken = token,
                onOpen = {
                    reconnectAttempt = 0
                    _terminalState.update {
                        it.copy(
                            streamTransport = StreamTransportMode.FASTAPI_WEBSOCKET,
                            wsState = it.wsState.copy(
                                marketConnected = true,
                                reconnectAttempt = 0,
                                isFallbackPolling = false,
                                lastError = null
                            )
                        )
                    }
                },
                onTick = { tick ->
                    if (_terminalState.value.replayState?.active == true) return@connectTickStream
                    if (tick.type == "cripsy_tick") {
                        if (tick.source != "CRIPSY_NATIVE" || tick.account_type != "PRACTICE" || tick.instrument != instrument) {
                            return@connectTickStream
                        }
                        val nativeTick = tick.tick ?: return@connectTickStream
                        val updated = mergeNativeTick(
                            existing = _terminalState.value.candles,
                            price = nativeTick.price,
                            atMillis = nativeTick.at_ms,
                            timeframeSeconds = tf.defaultExpirySec
                        )
                        _terminalState.update {
                            it.copy(cripsyTicks = (it.cripsyTicks + nativeTick).takeLast(100))
                        }
                        viewModelScope.launch {
                            applyAnalysis(updated, StreamTransportMode.FASTAPI_WEBSOCKET, null)
                            _livePracticeSession.update { session -> session?.copy(marketPrice = nativeTick.price) }
                        }
                    } else {
                        val incoming = tick.candle?.toDomain() ?: return@connectTickStream
                        val current = _terminalState.value.candles
                        val updated = mergeCandleTick(current, incoming)
                        wsTickCounter++
                        viewModelScope.launch {
                            val intel = if (wsTickCounter % 4 == 0 && backendClient.isValidHttpUrl(baseUrl)) {
                                backendClient.fetchMarketIntelligence(baseUrl, token, instrument).getOrNull()
                            } else null
                            applyAnalysis(updated, StreamTransportMode.FASTAPI_WEBSOCKET, intel)
                            maybeRunAutoTradeCycle()
                        }
                    }
                },
                onFailure = { reason ->
                    wsFailed = true
                    _terminalState.update {
                        it.copy(
                            wsState = it.wsState.copy(
                                marketConnected = false,
                                lastError = reason
                            )
                        )
                    }
                }
            )

            if (signalWsUrl != null) {
                backendClient.connectSignalStream(
                    wsUrl = signalWsUrl,
                    bearerToken = token,
                    onOpen = {
                        _terminalState.update {
                            it.copy(wsState = it.wsState.copy(signalConnected = true))
                        }
                    },
                    onSignal = { signalDto ->
                        if (_terminalState.value.replayState?.active == true) return@connectSignalStream
                        val pushedSignal = signalDto.signal?.toDomain("FastAPI WS Signal") ?: return@connectSignalStream
                        _terminalState.update { it.copy(signalAnalysis = pushedSignal) }
                    },
                    onFailure = {
                        _terminalState.update {
                            it.copy(wsState = it.wsState.copy(signalConnected = false))
                        }
                    }
                )
            }

            if (systemWsUrl != null) {
                backendClient.connectSystemStream(
                    wsUrl = systemWsUrl,
                    bearerToken = token,
                    onOpen = {
                        _terminalState.update {
                            it.copy(wsState = it.wsState.copy(systemConnected = true))
                        }
                    },
                    onSystem = { sys ->
                        _backendHealth.update {
                            it.copy(
                                connected = sys.connector_connected,
                                connectorName = sys.connector,
                                liveAuthorized = sys.live_authorized
                            )
                        }
                        _terminalState.update {
                            it.copy(
                                unresolvedOrdersCount = sys.unresolved_orders_count,
                                activeModelDriftStatus = DriftStatus.safeValueOf(sys.active_model_drift_status),
                                activeModelDriftScore = sys.active_model_drift_score,
                                activeModelDriftNotes = sys.active_model_drift_notes
                            )
                        }
                    },
                    onFailure = {
                        _terminalState.update {
                            it.copy(wsState = it.wsState.copy(systemConnected = false))
                        }
                    }
                )
            }

            while (viewModelScope.isActive && !wsFailed) {
                delay(1500L)
            }
            if (!viewModelScope.isActive) return
            reconnectAttempt++
            if (reconnectAttempt <= 3) {
                _terminalState.update {
                    it.copy(wsState = it.wsState.copy(reconnectAttempt = reconnectAttempt))
                }
                delay(backendClient.computeWsReconnectDelayMs(reconnectAttempt - 1))
            }
        }

        // Never replace a failed Cripsy live feed with synthetic simulation candles.
        backendClient.disconnectTickStream()
        if (_backendHealth.value.connectorName.contains("cripsy", ignoreCase = true)) {
            _terminalState.update {
                it.copy(
                    streamTransport = StreamTransportMode.FASTAPI_REST,
                    wsState = it.wsState.copy(
                        marketConnected = false,
                        signalConnected = false,
                        systemConnected = false,
                        isFallbackPolling = false,
                        lastError = "Cripsy native Tick Stream disconnected; synthetic fallback is disabled."
                    )
                )
            }
            return
        }
        // Non-Cripsy connectors retain the existing local simulation fallback.
        _terminalState.update {
            it.copy(
                streamTransport = StreamTransportMode.LOCAL_SIMULATION,
                wsState = it.wsState.copy(
                    marketConnected = false,
                    signalConnected = false,
                    systemConnected = false,
                    isFallbackPolling = true
                )
            )
        }
        runLocalSimulationLoop()
    }

    private suspend fun runLocalSimulationLoop() {
        while (viewModelScope.isActive) {
            delay(1200L)
            val state = _terminalState.value
            if (state.replayState?.active == true) continue
            val nextCandles = simEngine.nextTick(
                currentCandles = state.candles,
                instrumentSymbol = state.selectedInstrument,
                timeframeSeconds = state.selectedTimeframe.defaultExpirySec
            )
            applyAnalysis(nextCandles, StreamTransportMode.LOCAL_SIMULATION, null)
            maybeRunAutoTradeCycle()
        }
    }

    private suspend fun maybeRunAutoTradeCycle() {
        autoCycleCounter++
        if (_backendHealth.value.connected && _backendHealth.value.connectorName.contains("cripsy", ignoreCase = true)) return
        val activePolicy = currentRiskPolicy()
        val term = _terminalState.value
        val latestSignal = term.signalAnalysis
        val latestCandleTs = term.candles.lastOrNull()?.timestampMillis ?: 0L
        if (practiceSession.value.isAuthenticated &&
            activePolicy.autoTradeEnabled &&
            !activePolicy.emergencyStopped &&
            term.replayState?.active != true &&
            !term.isOrderInFlight &&
            latestSignal != null &&
            latestSignal.direction != TradeDirection.NO_TRADE &&
            latestSignal.confidenceScore >= effectiveActiveStrategy().minConfidence &&
            (latestCandleTs > lastAutoTradeCandleTs || autoCycleCounter % 5 == 0)
        ) {
            lastAutoTradeCandleTs = latestCandleTs
            runTradePipeline(forcedDirection = null, isAuto = true)
        }
    }

    private fun mergeNativeTick(
        existing: List<Candle>,
        price: Double,
        atMillis: Long,
        timeframeSeconds: Int
    ): List<Candle> {
        if (!price.isFinite() || price <= 0.0 || atMillis <= 0L || timeframeSeconds <= 0) return existing
        val bucketSize = timeframeSeconds.toLong() * 1000L
        val bucket = (atMillis / bucketSize) * bucketSize
        val last = existing.lastOrNull()
        if (last == null || bucket > last.timestampMillis) {
            return (existing + Candle(
                timestampMillis = bucket,
                open = price,
                high = price,
                low = price,
                close = price,
                volume = 1.0
            )).takeLast(120)
        }
        if (bucket < last.timestampMillis) return existing
        val updated = last.copy(
            high = maxOf(last.high, price),
            low = minOf(last.low, price),
            close = price,
            volume = last.volume + 1.0
        )
        return existing.dropLast(1) + updated
    }

    private fun mergeCandleTick(existing: List<Candle>, incoming: Candle): List<Candle> {
        if (existing.isEmpty()) return listOf(incoming)
        val last = existing.last()
        return when {
            incoming.timestampMillis == last.timestampMillis -> existing.dropLast(1) + incoming
            incoming.timestampMillis > last.timestampMillis -> (existing + incoming).takeLast(120)
            else -> existing
        }
    }

    private fun applyAnalysis(
        candles: List<Candle>,
        transport: StreamTransportMode,
        remoteIntel: MarketIntelligenceResponseDto?
    ) {
        val strategy = effectiveActiveStrategy()
        val localSnapshot = TechnicalAnalysisEngine.analyze(candles, strategy)
        val remoteSnap = remoteIntel?.signal?.technical_snapshot
        val snapshot = if (remoteSnap != null) {
            localSnapshot.copy(
                adx = if (remoteSnap.adx > 0.0) remoteSnap.adx else localSnapshot.adx,
                plusDi = if (remoteSnap.plus_di > 0.0) remoteSnap.plus_di else localSnapshot.plusDi,
                minusDi = if (remoteSnap.minus_di > 0.0) remoteSnap.minus_di else localSnapshot.minusDi,
                stochasticK = remoteSnap.stochastic_k.takeIf { it in 0.0..100.0 } ?: localSnapshot.stochasticK,
                stochasticD = remoteSnap.stochastic_d.takeIf { it in 0.0..100.0 } ?: localSnapshot.stochasticD,
                vwap = if (remoteSnap.vwap > 0.0) remoteSnap.vwap else localSnapshot.vwap,
                vwapReliable = remoteSnap.vwap_reliable || localSnapshot.vwapReliable,
                regime = MarketRegime.safeValueOf(remoteSnap.regime)
            )
        } else {
            localSnapshot
        }
        val activeSelectedId = selectedMlModelId.value
        val activeCatalogModel = selectableMlModels.value.firstOrNull { it.modelId == activeSelectedId }
        val localMlSignal = LocalMlModelEngine.evaluate(candles, snapshot, strategy, activeSelectedId)
        val signal = if (activeCatalogModel?.origin == MlModelOrigin.FASTAPI_BACKEND && remoteIntel?.signal != null) {
            remoteIntel.signal.toDomain("${activeCatalogModel.displayName} (FastAPI ML)")
        } else {
            localMlSignal
        }
        val mtfReport = remoteIntel?.mtf_report?.toDomain()
            ?: MultiTimeframeLocalEngine.evaluateLocalMtf(_terminalState.value.selectedInstrument, candles, strategy)
        val dataQuality = remoteIntel?.data_quality?.toDomain()
            ?: MultiTimeframeLocalEngine.inspectDataQuality(candles)

        val policy = currentRiskPolicy()
        val todaySummary = todaySummary()
        val openExposure = currentTrades().filter { it.status == TradeStatus.OPEN.name }.sumOf { it.amount }
        val mode = currentExecutionMode()

        val riskCheck = RiskManagementEngine.validateOrder(
            policy = policy,
            todaySummary = todaySummary,
            openExposure = openExposure,
            requestedAmount = strategy.tradeAmount,
            direction = signal.direction,
            mode = mode,
            backendReadyForLive = _backendHealth.value.liveAuthorized,
            lastLossTimestampMillis = _terminalState.value.lastLossTimestampMillis
        )

        val currentReport = _terminalState.value.strategyReport
        val updatedReport = if (transport == StreamTransportMode.LOCAL_SIMULATION || currentReport == null) {
            LocalStrategySelectorEngine.evaluate(
                candles = candles,
                currentRegime = snapshot.regime,
                settledTrades = currentTrades(),
                autoSelect = _terminalState.value.autoSelectStrategy,
                pinnedStrategyId = _terminalState.value.pinnedStrategyId
            )
        } else {
            currentReport
        }

        _terminalState.update {
            it.copy(
                candles = candles,
                technicalSnapshot = snapshot,
                signalAnalysis = signal,
                mtfReport = mtfReport,
                dataQuality = dataQuality,
                streamTransport = transport,
                riskValidation = riskCheck,
                strategyReport = updatedReport
            )
        }
    }

    // --- Simulator Replay Controls (Phase 2 Integration, Zero Look-Ahead) ---

    fun startReplayMode() {
        viewModelScope.launch {
            _terminalState.update { it.copy(isReplayBusy = true) }
            backendClient.disconnectTickStream()
            val instrument = _terminalState.value.selectedInstrument
            val settings = integrationSettings.value
            val token = credentialVault.getBackendToken()

            if (_backendHealth.value.connected && backendClient.isValidHttpUrl(settings.backendBaseUrl)) {
                val remote = backendClient.startReplay(settings.backendBaseUrl, token, instrument, 240, 180)
                if (remote.isSuccess) {
                    applyBackendReplayResponse(remote.getOrThrow(), settings.backendBaseUrl, token)
                    _terminalState.update { it.copy(isReplayBusy = false) }
                    return@launch
                }
            }

            // Local deterministic replay fallback with strict cursor slicing
            localReplayBuffer = simEngine.generateInitialCandles(instrument, 60, 180)
            val initialSlice = localReplayBuffer.take(120)
            val replayState = ReplaySessionState(
                active = true,
                sessionId = "local-${System.currentTimeMillis()}",
                instrument = instrument,
                timeframe = "1m",
                cursorIndex = initialSlice.size,
                totalBars = localReplayBuffer.size,
                cursorTimestamp = initialSlice.last().timestampMillis,
                isBackendBacked = false
            )
            _terminalState.update { it.copy(replayState = replayState, isReplayBusy = false) }
            applyAnalysis(initialSlice, StreamTransportMode.LOCAL_SIMULATION, null)
            _snackbarMessage.value = "เริ่มโหมด Simulator Replay (Zero Look-Ahead)"
        }
    }

    fun stepReplay(steps: Int = 1) {
        viewModelScope.launch {
            val replay = _terminalState.value.replayState ?: return@launch
            _terminalState.update { it.copy(isReplayBusy = true) }
            val settings = integrationSettings.value
            val token = credentialVault.getBackendToken()

            if (replay.isBackendBacked && backendClient.isValidHttpUrl(settings.backendBaseUrl)) {
                val remote = backendClient.stepReplay(settings.backendBaseUrl, token, steps)
                if (remote.isSuccess) {
                    applyBackendReplayResponse(remote.getOrThrow(), settings.backendBaseUrl, token)
                    _terminalState.update { it.copy(isReplayBusy = false) }
                    return@launch
                }
            }

            val nextCursor = (replay.cursorIndex + steps).coerceAtMost(localReplayBuffer.size)
            val visible = localReplayBuffer.take(nextCursor)
            val updatedReplay = replay.copy(
                cursorIndex = nextCursor,
                cursorTimestamp = visible.lastOrNull()?.timestampMillis ?: replay.cursorTimestamp
            )
            _terminalState.update { it.copy(replayState = updatedReplay, isReplayBusy = false) }
            applyAnalysis(visible, StreamTransportMode.LOCAL_SIMULATION, null)
        }
    }

    fun resetReplay() {
        viewModelScope.launch {
            val replay = _terminalState.value.replayState ?: return@launch
            _terminalState.update { it.copy(isReplayBusy = true) }
            val settings = integrationSettings.value
            val token = credentialVault.getBackendToken()

            if (replay.isBackendBacked && backendClient.isValidHttpUrl(settings.backendBaseUrl)) {
                val remote = backendClient.resetReplay(settings.backendBaseUrl, token)
                if (remote.isSuccess) {
                    applyBackendReplayResponse(remote.getOrThrow(), settings.backendBaseUrl, token)
                    _terminalState.update { it.copy(isReplayBusy = false) }
                    return@launch
                }
            }

            val initialSlice = localReplayBuffer.take(120)
            _terminalState.update {
                it.copy(
                    replayState = replay.copy(
                        cursorIndex = initialSlice.size,
                        cursorTimestamp = initialSlice.lastOrNull()?.timestampMillis ?: 0L
                    ),
                    isReplayBusy = false
                )
            }
            applyAnalysis(initialSlice, StreamTransportMode.LOCAL_SIMULATION, null)
        }
    }

    fun exitReplayMode() {
        _terminalState.update { it.copy(replayState = null, isReplayBusy = false) }
        startMarketStream()
    }

    private suspend fun applyBackendReplayResponse(
        res: ReplayEvaluationResponseDto,
        baseUrl: String,
        token: String?
    ) {
        val replayState = res.replay_state.toDomain()
        val history = backendClient.fetchCandleHistory(
            baseUrl = baseUrl,
            bearerToken = token,
            instrument = replayState.instrument,
            timeframe = "1m",
            limit = replayState.totalBars.coerceIn(60, 500)
        ).getOrDefault(_terminalState.value.candles)

        // Strictly prevent look-ahead bias on chart
        val visibleCandles = history.filter { it.timestampMillis <= replayState.cursorTimestamp }
            .ifEmpty { _terminalState.value.candles }

        _terminalState.update { it.copy(replayState = replayState) }
        applyAnalysis(
            candles = visibleCandles,
            transport = StreamTransportMode.FASTAPI_REST,
            remoteIntel = MarketIntelligenceResponseDto(
                instrument = replayState.instrument,
                data_quality = res.data_quality,
                mtf_report = res.mtf_report,
                signal = res.signal
            )
        )
    }

    // --- Execution Lifecycle ---

    fun executeManualOrder(requestedDirection: TradeDirection? = null) {
        appendTerminalLog(
            TerminalLogLevel.INFO,
            "MANUAL",
            "Manual request: ${requestedDirection?.name ?: "AI CYCLE"}"
        )
        viewModelScope.launch { runTradePipeline(forcedDirection = requestedDirection, isAuto = false) }
    }

    private suspend fun runTradePipeline(forcedDirection: TradeDirection?, isAuto: Boolean) {
        if (_terminalState.value.isOrderInFlight) return
        val isCripsyPractice = _backendHealth.value.connected &&
            _backendHealth.value.connectorName.contains("cripsy", ignoreCase = true)
        if (isCripsyPractice) {
            val session = practiceSession.value
            if (!session.isAuthenticated || !session.connected ||
                !session.accountType.equals("PRACTICE", ignoreCase = true) ||
                session.connectionMode != PracticeConnectionMode.HYBRID_BACKEND
            ) {
                finishPipeline(ExecutionStage.IDLE, "Cripsy Practice ยังไม่ยืนยันบัญชี Practice — ปิดคำสั่งซื้อขาย")
                return
            }
            if (isAuto) {
                finishPipeline(ExecutionStage.IDLE, "Cripsy Phase C1 เปิดเฉพาะ Manual Trade; Auto Trade ยังปิดอยู่")
                return
            }
        }
        _terminalState.update { it.copy(isOrderInFlight = true, executionStage = ExecutionStage.MARKET_DATA) }

        try {
            val candles = _terminalState.value.candles
            delay(100)
            _terminalState.update { it.copy(executionStage = ExecutionStage.DATA_VALIDATION) }
            if (candles.size < 25) {
                finishPipeline(ExecutionStage.IDLE, "ข้อมูลแท่งเทียนยังไม่พร้อมสำหรับการตัดสินใจ")
                return
            }

            val strategy = effectiveActiveStrategy()
            _terminalState.update { it.copy(executionStage = ExecutionStage.MARKET_ANALYSIS) }
            val snapshot = TechnicalAnalysisEngine.analyze(candles, strategy)

            _terminalState.update { it.copy(executionStage = ExecutionStage.AI_SIGNAL) }
            val selectedModelId = selectedMlModelId.value
            val selectedModel = selectableMlModels.value.firstOrNull { it.modelId == selectedModelId }
            val modelTag = selectedModel?.displayName ?: "XGBoost Ensemble"
            val currentSignal = _terminalState.value.signalAnalysis
                ?: LocalMlModelEngine.evaluate(candles, snapshot, strategy, selectedModelId)
            val directionToUse = forcedDirection ?: currentSignal.direction

            _terminalState.update { it.copy(executionStage = ExecutionStage.STRATEGY_VALIDATION) }
            if (directionToUse == TradeDirection.NO_TRADE) {
                finishPipeline(ExecutionStage.IDLE, "AI แนะนำ NO TRADE — รอจังหวะที่ชัดเจนกว่านี้")
                return
            }

            _terminalState.update { it.copy(executionStage = ExecutionStage.RISK_VALIDATION) }
            val policy = currentRiskPolicy()
            val today = todaySummary()
            val openExposure = currentTrades().filter { it.status == TradeStatus.OPEN.name }.sumOf { it.amount }
            val mode = currentExecutionMode()

            val riskResult = RiskManagementEngine.validateOrder(
                policy = policy,
                todaySummary = today,
                openExposure = openExposure,
                requestedAmount = strategy.tradeAmount,
                direction = directionToUse,
                mode = mode,
                backendReadyForLive = _backendHealth.value.liveAuthorized,
                lastLossTimestampMillis = _terminalState.value.lastLossTimestampMillis
            )

            if (!riskResult.allowed) {
                if (isAuto && (policy.emergencyStopped || riskResult.remainingDailyTrades == 0 || riskResult.remainingLossBudget <= 0.0)) {
                    localRepository.saveRiskPolicy(policy.copy(autoTradeEnabled = false))
                    dispatchAlerts(
                        isRiskAlert = true,
                        title = "RISK GUARD LOCKOUT",
                        lines = listOf("${strategy.instrument}: ${riskResult.reason}", "ระงับ Auto-Trade อัตโนมัติแล้ว")
                    )
                }
                finishPipeline(ExecutionStage.IDLE, riskResult.reason)
                return
            }

            _terminalState.update { it.copy(executionStage = ExecutionStage.EXECUTION_AUTH) }
            val spec = SUPPORTED_INSTRUMENTS.firstOrNull { it.symbol == strategy.instrument }
                ?: SUPPORTED_INSTRUMENTS.first()
            val entryPrice = candles.last().close
            val investmentMode = _terminalState.value.tradingInvestmentMode
            if (investmentMode != TradingInvestmentMode.BINARY) {
                finishPipeline(
                    ExecutionStage.IDLE,
                    "Phase C1 เปิดเฉพาะ Classic Binary; โหมดอื่นยังไม่อนุญาตให้ส่งคำสั่ง"
                )
                return
            }
            // AI Duration policy is separate from chart timeframe. The current
            // Phase C1 Classic Binary executor has one verified broker duration (900s).
            // Short Turbo durations remain blocked until their executor/settlement path is verified.
            val analysisTimeframe = _terminalState.value.selectedTimeframe
            val preferredDurationSeconds = analysisTimeframe.defaultExpirySec
            val executionExpirySeconds = IqOptionProtocolCodec.selectDurationSeconds(
                mode = investmentMode,
                preferredDurationSeconds = preferredDurationSeconds,
                confidenceScore = currentSignal.confidenceScore,
                marketRegime = currentSignal.regime.name
            )
            val verifiedExpirySeconds = IqOptionProtocolCodec.requestedExpirySecondsForMode(
                mode = investmentMode,
                selectedExpirySeconds = executionExpirySeconds
            )

            appendTerminalLog(
                TerminalLogLevel.INFO,
                "DURATION",
                "AI duration policy: analysis_tf=${analysisTimeframe.code}, preferred_duration=${preferredDurationSeconds}s, selected_duration=${verifiedExpirySeconds}s, broker_supported=${IqOptionProtocolCodec.supportedDurationsForMode(investmentMode).joinToString()}s, confidence=${currentSignal.confidenceScore}, regime=${currentSignal.regime.name}"
            )
            _terminalState.update { it.copy(executionStage = ExecutionStage.ORDER_SUBMISSION) }
            val sessionNow = practiceSession.value
            val isReplayActive = _terminalState.value.replayState?.active == true

            if (sessionNow.connectionMode == PracticeConnectionMode.IQ_OPTION_DIRECT && !isReplayActive) {
                if (mode != ExecutionMode.SIMULATION) {
                    finishPipeline(ExecutionStage.IDLE, "บัญชี Practice ล็อกไว้เฉพาะโหมด SIMULATION เท่านั้น")
                    return
                }
                if (!iqOptionClient.isConnected || iqOptionClient.practiceBalanceId == null) {
                    val savedSsid = credentialVault.getIqOptionSsid()
                    val savedPass = credentialVault.getPracticePassword()
                    val reconn = iqOptionClient.reconnectWithSavedCredentials(
                        savedSsid = savedSsid,
                        email = sessionNow.email,
                        savedPassword = savedPass
                    )
                    when (reconn) {
                        is IqOptionAuthOutcome.Success -> {
                            val statusMsg = "เชื่อมต่อ IQ Option Practice จริงแล้ว (Balance ID #${reconn.balanceInfo.balanceId})"
                            credentialVault.savePracticeSession(
                                authenticated = true,
                                email = sessionNow.email,
                                password = savedPass,
                                displayName = sessionNow.displayName,
                                connectionMode = PracticeConnectionMode.IQ_OPTION_DIRECT,
                                rememberSession = sessionNow.rememberSession,
                                connectorName = "IQ Option Practice (Real)",
                                sessionId = reconn.sessionId,
                                balance = reconn.balanceInfo.amount,
                                statusDetail = statusMsg,
                                balanceId = reconn.balanceInfo.balanceId,
                                currency = reconn.balanceInfo.currency,
                                iqSsid = reconn.ssid
                            )
                            localRepository.updateUserBalanceAndMode(
                                userId = currentUserId,
                                newBalance = reconn.balanceInfo.amount,
                                mode = ExecutionMode.SIMULATION,
                                markSavedTimestamp = true
                            )
                            _livePracticeSession.update { s ->
                                (s ?: sessionNow).copy(
                                    isAuthenticated = true,
                                    connected = true,
                                    connectorName = "IQ Option Practice (Real)",
                                    practiceBalance = reconn.balanceInfo.amount,
                                    practiceBalanceId = reconn.balanceInfo.balanceId,
                                    currency = reconn.balanceInfo.currency,
                                    latencyMs = reconn.latencyMs,
                                    sessionId = reconn.sessionId,
                                    statusDetail = statusMsg,
                                    isRealBrokerSession = true
                                )
                            }
                        }
                        is IqOptionAuthOutcome.RequiresTwoFactor -> {
                            _livePracticeSession.update { s ->
                                (s ?: sessionNow).copy(
                                    connected = false,
                                    requiresTwoFactor = true,
                                    twoFactorToken = reconn.twoFactorToken,
                                    twoFactorMethod = reconn.method,
                                    statusDetail = reconn.detail
                                )
                            }
                            finishPipeline(ExecutionStage.IDLE, reconn.detail)
                            return
                        }
                        is IqOptionAuthOutcome.Error -> {
                            finishPipeline(
                                ExecutionStage.IDLE,
                                "ไม่สามารถเชื่อมต่อบัญชี IQ Option Practice อัตโนมัติได้: ${reconn.message}"
                            )
                            return
                        }
                    }
                }

                val orderRes = iqOptionClient.placePracticeOption(
                    instrument = strategy.instrument,
                    direction = directionToUse.name,
                    amount = strategy.tradeAmount,
                    expirySeconds = executionExpirySeconds,
                    fallbackEntryPrice = entryPrice,
                    investmentMode = investmentMode
                )
                if (orderRes.isFailure) {
                    val safeErr = SecretRedactor.redact(orderRes.exceptionOrNull()?.localizedMessage)
                        .ifBlank { "ส่งคำสั่งไม่สำเร็จ" }
                    finishPipeline(ExecutionStage.IDLE, "ส่งคำสั่ง IQ Option Practice ไม่สำเร็จ: $safeErr")
                    return
                }
                val ack = orderRes.getOrThrow()
                if (!ack.accepted) {
                    finishPipeline(
                        ExecutionStage.IDLE,
                        "IQ Option ปฏิเสธคำสั่ง Practice: ${ack.rejectedReason ?: "Rejected"}"
                    )
                    return
                }

                // open-option ACK confirms acceptance and order ID, but does not echo
                // contract type or expiry. These are submitted/calculated values only.
                val submittedContractLabel = when (ack.optionTypeId) {
                    3 -> "TURBO"
                    1 -> "BINARY"
                    8 -> "DIGITAL"
                    else -> "UNKNOWN"
                }
                val acceptedAtBrokerEpochSec = iqOptionClient.serverNowEpochSec()
                val expectedRemainingSec = (ack.expiresAtSec - acceptedAtBrokerEpochSec).coerceAtLeast(0L)
                appendTerminalLog(
                    TerminalLogLevel.INFO,
                    "ORDER_ACCEPTED",
                    "Practice order accepted: broker_id=${ack.brokerOrderId}, requested_mode=${investmentMode.name}, submitted_option_type_id=${ack.optionTypeId}($submittedContractLabel), requested_expiry=${executionExpirySeconds}s, locally_calculated_expiry_epoch=${ack.expiresAtSec}, expected_remaining_at_acceptance=${expectedRemainingSec}s; Broker ACK does not confirm contract type/expiry"
                )

                val updatedPracticeBal = iqOptionClient.currentPracticeBalance
                localRepository.updateUserBalanceAndMode(
                    userId = currentUserId,
                    newBalance = updatedPracticeBal,
                    mode = ExecutionMode.SIMULATION,
                    markSavedTimestamp = true
                )
                _livePracticeSession.update { it?.copy(practiceBalance = updatedPracticeBal) }

                val routedLabel = ack.activeLabel.ifBlank { strategy.instrument }
                val iqTradeId = "iq_${ack.brokerOrderId}"
                val pendingIqTrade = TradeRecord(
                    id = iqTradeId,
                    userId = currentUserId,
                    instrument = routedLabel,
                    timeframe = _terminalState.value.selectedTimeframe.code,
                    direction = directionToUse.name,
                    mode = ExecutionMode.DEMO.name,
                    amount = strategy.tradeAmount,
                    payoutRate = ack.profitPercent / 100.0,
                    entryPrice = ack.entryPrice,
                    exitPrice = 0.0,
                    status = TradeStatus.OPEN.name,
                    pnl = 0.0,
                    strategyName = strategy.name,
                    marketRegime = snapshot.regime.name,
                    confidenceScore = currentSignal.confidenceScore,
                    calibratedProbability = currentSignal.calibratedProbability,
                    explanation = "${currentSignal.explanation} [IQ Practice #${ack.brokerOrderId} | $routedLabel | Model: $modelTag]"
                )
                localRepository.createTrade(pendingIqTrade)
                    .onFailure {
                        appendTerminalLog(TerminalLogLevel.ERROR, "PENDING_PERSIST", "Trade journal write failed after broker acceptance #${ack.brokerOrderId}: ${it.localizedMessage}")
                    }

                val meta = PendingIqTradeMeta(
                    localTradeId = iqTradeId,
                    brokerOrderId = ack.brokerOrderId,
                    instrument = routedLabel,
                    direction = directionToUse,
                    amount = strategy.tradeAmount,
                    entryPrice = ack.entryPrice,
                    expiresAtSec = ack.expiresAtSec
                )
                pendingIqTrades[iqTradeId] = meta
                localRepository.savePendingIqPracticeOrder(
                    userId = currentUserId,
                    localTradeId = meta.localTradeId,
                    brokerOrderId = meta.brokerOrderId,
                    instrument = meta.instrument,
                    direction = meta.direction.name,
                    amount = meta.amount,
                    entryPrice = meta.entryPrice,
                    expiresAtSec = meta.expiresAtSec
                ).onFailure {
                    appendTerminalLog(TerminalLogLevel.ERROR, "PENDING_PERSIST", "Could not persist accepted broker order #${meta.brokerOrderId}; keep it unresolved in memory and reconcile manually: ${it.localizedMessage}")
                }
                _terminalState.update {
                    it.copy(
                        unresolvedOrdersCount = pendingIqTrades.size,
                        lastOrderCorrelationId = ack.brokerOrderId,
                        lastOrderLifecycleState = OrderLifecycleState.PENDING
                    )
                }
                dispatchAlerts(
                    isSignal = true,
                    title = "IQ OPTION PRACTICE • ${directionToUse.name}",
                    lines = listOf(
                        "$routedLabel #${ack.brokerOrderId} • $${format2(strategy.tradeAmount)}",
                        "เข้า ${formatPrice(ack.entryPrice)} • ยอดคงเหลือ $${format2(updatedPracticeBal)}"
                    )
                )
                finishPipeline(
                    ExecutionStage.RESULT_VERIFICATION,
                    "เปิดออเดอร์ IQ Option Practice $routedLabel #${ack.brokerOrderId} แล้ว — รอผลหมดอายุ"
                )
                startIqOptionSettlementWatcher(meta)
                return
            }

            val settings = integrationSettings.value
            val useBackendExecution = _backendHealth.value.connected &&
                !isReplayActive &&
                backendClient.isValidHttpUrl(settings.backendBaseUrl)

            if (useBackendExecution && investmentMode in setOf(
                    TradingInvestmentMode.DIGITAL,
                    TradingInvestmentMode.FUTURE
                )
            ) {
                finishPipeline(
                    ExecutionStage.IDLE,
                    "Backend Connector ยังไม่รองรับ ${investmentMode.labelTh} — งดส่งคำสั่งเพื่อป้องกันการส่งผิดประเภท"
                )
                return
            }

            if (useBackendExecution) {
                val backendToken = credentialVault.getBackendToken()
                val remoteSubmit = backendClient.submitOrder(
                    baseUrl = settings.backendBaseUrl,
                    bearerToken = backendToken,
                    request = OrderSubmitRequestDto(
                        instrument = strategy.instrument,
                        timeframe = _terminalState.value.selectedTimeframe.code,
                        direction = directionToUse.name,
                        amount = strategy.tradeAmount,
                        expiry_seconds = executionExpirySeconds,
                        mode = if (isCripsyPractice) ExecutionMode.DEMO.name else mode.name,
                        idempotency_key = UUID.randomUUID().toString()
                    )
                )
                if (remoteSubmit.isFailure) {
                    refreshBackendExecutionState(settings.backendBaseUrl, backendToken)
                    val safeErr = SecretRedactor.redact(remoteSubmit.exceptionOrNull()?.localizedMessage, backendToken)
                    finishPipeline(
                        ExecutionStage.IDLE,
                        "คำสั่งถูกปฏิเสธโดย Backend: $safeErr"
                    )
                    return
                }

                val dto = remoteSubmit.getOrThrow()
                val lifecycle = OrderLifecycleState.safeValueOf(dto.lifecycle_state)
                _terminalState.update {
                    it.copy(
                        lastOrderCorrelationId = dto.correlation_id.ifBlank { null },
                        lastOrderLifecycleState = lifecycle
                    )
                }

                if (lifecycle == OrderLifecycleState.PENDING || lifecycle == OrderLifecycleState.UNKNOWN) {
                    val openTrade = TradeRecord(
                        id = dto.order_id.ifBlank { "sql_${UUID.randomUUID().toString().take(12)}" },
                        userId = currentUserId,
                        instrument = strategy.instrument,
                        timeframe = _terminalState.value.selectedTimeframe.code,
                        direction = directionToUse.name,
                        mode = if (isCripsyPractice) ExecutionMode.DEMO.name else mode.name,
                        amount = strategy.tradeAmount,
                        payoutRate = spec.payoutRate,
                        entryPrice = dto.entry_price,
                        exitPrice = 0.0,
                        status = TradeStatus.toNormalizedStatus(lifecycle.name),
                        pnl = 0.0,
                        strategyName = strategy.name,
                        marketRegime = snapshot.regime.name,
                        confidenceScore = currentSignal.confidenceScore,
                        calibratedProbability = currentSignal.calibratedProbability,
                        explanation = "${currentSignal.explanation} [Corr: ${dto.correlation_id} | State: ${lifecycle.name}]"
                    )
                    localRepository.createTrade(openTrade)
                    refreshBackendExecutionState(settings.backendBaseUrl, backendToken)
                    finishPipeline(
                        ExecutionStage.IDLE,
                        "คำสั่ง ${dto.correlation_id} สถานะ ${lifecycle.name} — กรุณากด Reconcile ก่อนเปิดไม้ใหม่"
                    )
                    return
                }

                if (lifecycle == OrderLifecycleState.REJECTED || lifecycle == OrderLifecycleState.FAILED) {
                    refreshBackendExecutionState(settings.backendBaseUrl, backendToken)
                    finishPipeline(
                        ExecutionStage.IDLE,
                        "คำสั่งไม่สำเร็จ (${lifecycle.name}): ${dto.message.orEmpty()}"
                    )
                    return
                }

                // Settled cleanly by Backend BrokerConnector
                _terminalState.update { it.copy(executionStage = ExecutionStage.RESULT_VERIFICATION) }
                val outcome = dto.settlement_outcome ?: dto.status
                val won = outcome.equals(TradeStatus.WON.name, ignoreCase = true)
                val finalStatus = if (won) TradeStatus.WON else TradeStatus.LOST

                _terminalState.update { it.copy(executionStage = ExecutionStage.TRADE_LOGGING) }
                val settledTrade = TradeRecord(
                    id = dto.order_id.ifBlank { "sql_${UUID.randomUUID().toString().take(12)}" },
                    userId = currentUserId,
                    instrument = strategy.instrument,
                    timeframe = _terminalState.value.selectedTimeframe.code,
                    direction = directionToUse.name,
                    mode = if (isCripsyPractice) ExecutionMode.DEMO.name else mode.name,
                    amount = strategy.tradeAmount,
                    payoutRate = spec.payoutRate,
                    entryPrice = dto.entry_price,
                    exitPrice = dto.exit_price,
                    status = TradeStatus.toNormalizedStatus(finalStatus.name),
                    pnl = dto.pnl,
                    strategyName = strategy.name,
                    marketRegime = snapshot.regime.name,
                    confidenceScore = currentSignal.confidenceScore,
                    calibratedProbability = currentSignal.calibratedProbability,
                    explanation = "${currentSignal.explanation} [Model: $modelTag | Corr: ${dto.correlation_id}]"
                )
                localRepository.createTrade(settledTrade)

                _terminalState.update { it.copy(executionStage = ExecutionStage.PERFORMANCE_EVAL) }
                updateProfileAndDailySummary(pnl = dto.pnl, won = won)
                if (!won) {
                    _terminalState.update { it.copy(lastLossTimestampMillis = System.currentTimeMillis()) }
                }
                refreshBackendExecutionState(settings.backendBaseUrl, backendToken)

                val resultBadge = if (won) "WON (+$${format2(dto.pnl)})" else "LOST (-$${format2(strategy.tradeAmount)})"
                dispatchAlerts(
                    isTradeResult = true,
                    title = "TRADE SETTLED • $resultBadge",
                    lines = listOf(
                        "${strategy.instrument} ${directionToUse.name}: ${formatPrice(dto.entry_price)} -> ${formatPrice(dto.exit_price)}",
                        "Corr: ${dto.correlation_id} | Balance: $${format2(currentBalance() + dto.pnl)}"
                    )
                )
                finishPipeline(
                    ExecutionStage.IDLE,
                    if (won) "ปิดออเดอร์ ${directionToUse.name} ชนะ +$${format2(dto.pnl)} (${dto.correlation_id})"
                    else "ปิดออเดอร์ ${directionToUse.name} ขาดทุน -$${format2(strategy.tradeAmount)} (${dto.correlation_id})"
                )
                return
            }

            val localTradeId = "sql_${UUID.randomUUID().toString().take(12)}"
            val pendingTrade = TradeRecord(
                id = localTradeId,
                userId = currentUserId,
                instrument = strategy.instrument,
                timeframe = _terminalState.value.selectedTimeframe.code,
                direction = directionToUse.name,
                mode = mode.name,
                amount = strategy.tradeAmount,
                payoutRate = spec.payoutRate,
                entryPrice = entryPrice,
                exitPrice = 0.0,
                status = TradeStatus.OPEN.name,
                pnl = 0.0,
                strategyName = strategy.name,
                marketRegime = snapshot.regime.name,
                confidenceScore = currentSignal.confidenceScore,
                calibratedProbability = currentSignal.calibratedProbability,
                explanation = "${currentSignal.explanation} [Model: $modelTag]"
            )
            localRepository.createTrade(pendingTrade)

            dispatchAlerts(
                isSignal = true,
                title = "IQ TRADING SIGNAL • ${directionToUse.name}",
                lines = listOf(
                    "${strategy.instrument} (${_terminalState.value.selectedTimeframe.code}) • ${mode.name}",
                    "เข้า ${formatPrice(entryPrice)} | Prob ${(currentSignal.calibratedProbability * 100).toInt()}% | Conf ${currentSignal.confidenceScore}%"
                )
            )

            _terminalState.update { it.copy(executionStage = ExecutionStage.RESULT_VERIFICATION) }
            repeat(3) {
                delay(1000L)
                val updated = simEngine.nextTick(
                    _terminalState.value.candles,
                    strategy.instrument,
                    _terminalState.value.selectedTimeframe.defaultExpirySec
                )
                applyAnalysis(updated, _terminalState.value.streamTransport, null)
            }

            val exitPrice = _terminalState.value.candles.last().close
            val won = when (directionToUse) {
                TradeDirection.CALL -> exitPrice > entryPrice
                TradeDirection.PUT -> exitPrice < entryPrice
                TradeDirection.NO_TRADE -> false
            }
            val finalStatus = if (won) TradeStatus.WON else TradeStatus.LOST
            val pnl = if (won) strategy.tradeAmount * spec.payoutRate else -strategy.tradeAmount

            _terminalState.update { it.copy(executionStage = ExecutionStage.TRADE_LOGGING) }
            localRepository.settleTrade(localTradeId, exitPrice, finalStatus, pnl)

            _terminalState.update { it.copy(executionStage = ExecutionStage.PERFORMANCE_EVAL) }
            updateProfileAndDailySummary(pnl = pnl, won = won)
            if (!won) {
                _terminalState.update { it.copy(lastLossTimestampMillis = System.currentTimeMillis()) }
            }

            val resultBadge = if (won) "WON (+$${format2(pnl)})" else "LOST (-$${format2(strategy.tradeAmount)})"
            dispatchAlerts(
                isTradeResult = true,
                title = "TRADE SETTLED • $resultBadge",
                lines = listOf(
                    "${strategy.instrument} ${directionToUse.name}: ${formatPrice(entryPrice)} -> ${formatPrice(exitPrice)}",
                    "Balance: $${format2(currentBalance() + pnl)}"
                )
            )
            finishPipeline(
                ExecutionStage.IDLE,
                if (won) "ปิดออเดอร์ ${directionToUse.name} ชนะ +$${format2(pnl)}"
                else "ปิดออเดอร์ ${directionToUse.name} ขาดทุน -$${format2(strategy.tradeAmount)}"
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Execution pipeline error", e)
            finishPipeline(ExecutionStage.IDLE, "เกิดข้อผิดพลาดในวงจรคำสั่ง: ${e.localizedMessage}")
        } finally {
            _terminalState.update { it.copy(isOrderInFlight = false) }
        }
    }

    // --- ML Governance (Phase 3 Integration) ---

    fun refreshMlModels() {
        viewModelScope.launch {
            val baseUrl = integrationSettings.value.backendBaseUrl
            if (!backendClient.isValidHttpUrl(baseUrl)) return@launch
            refreshMlModelsInternal(baseUrl, credentialVault.getBackendToken(), _terminalState.value.selectedInstrument)
        }
    }

    private suspend fun refreshMlModelsInternal(baseUrl: String, token: String?, instrument: String) {
        backendClient.fetchMlModels(baseUrl, token, instrument).onSuccess { list ->
            _mlModels.value = list
            val active = list.firstOrNull { it.isActive }
            _activeMlModel.value = active
            _terminalState.update {
                it.copy(
                    activeModelDriftStatus = active?.driftStatus ?: DriftStatus.HEALTHY,
                    activeModelDriftScore = active?.driftScore ?: 0.0,
                    activeModelDriftNotes = active?.driftNotes.orEmpty()
                )
            }
        }
    }

    fun trainMlModel(algorithm: String) {
        viewModelScope.launch {
            val baseUrl = integrationSettings.value.backendBaseUrl
            if (!backendClient.isValidHttpUrl(baseUrl)) {
                _snackbarMessage.value = "กรุณาตั้งค่า FastAPI Backend URL ก่อนเทรนโมเดล ML"
                return@launch
            }
            _isMlBusy.value = true
            val token = credentialVault.getBackendToken()
            val instrument = _terminalState.value.selectedInstrument
            backendClient.trainMlModel(baseUrl, token, instrument, algorithm)
                .onSuccess { item ->
                    refreshMlModelsInternal(baseUrl, token, instrument)
                    _snackbarMessage.value = "เทรน ${item.algorithm} เสร็จสิ้น: สถานะ ${item.status} (Acc ${(item.outOfSampleAccuracy * 100).toInt()}%)"
                }
                .onFailure {
                    _snackbarMessage.value = "เทรนโมเดล ML ไม่สำเร็จ: ${it.localizedMessage}"
                }
            _isMlBusy.value = false
        }
    }

    fun promoteMlModel(modelId: String) {
        viewModelScope.launch {
            val baseUrl = integrationSettings.value.backendBaseUrl
            if (!backendClient.isValidHttpUrl(baseUrl)) return@launch
            _isMlBusy.value = true
            val token = credentialVault.getBackendToken()
            val instrument = _terminalState.value.selectedInstrument
            backendClient.promoteMlModel(baseUrl, token, modelId)
                .onSuccess { promoted ->
                    refreshMlModelsInternal(baseUrl, token, instrument)
                    _snackbarMessage.value = "เปิดใช้งานโมเดล ${promoted.modelId.take(8)} สำหรับ Inference แล้ว"
                }
                .onFailure {
                    _snackbarMessage.value = "Promote โมเดลไม่สำเร็จ: ${it.localizedMessage}"
                }
            _isMlBusy.value = false
        }
    }

    fun checkMlModelDrift(modelId: String) {
        viewModelScope.launch {
            val baseUrl = integrationSettings.value.backendBaseUrl
            if (!backendClient.isValidHttpUrl(baseUrl)) {
                _snackbarMessage.value = "กรุณาเชื่อมต่อ FastAPI Backend ก่อนตรวจ Drift"
                return@launch
            }
            _isMlBusy.value = true
            val token = credentialVault.getBackendToken()
            val instrument = _terminalState.value.selectedInstrument
            backendClient.checkMlModelDrift(baseUrl, token, modelId)
                .onSuccess { report ->
                    refreshMlModelsInternal(baseUrl, token, instrument)
                    _terminalState.update {
                        it.copy(
                            activeModelDriftStatus = report.driftStatus,
                            activeModelDriftScore = report.driftScore,
                            activeModelDriftNotes = report.driftNotes,
                            lastDriftReport = report
                        )
                    }
                    _snackbarMessage.value = when (report.driftStatus) {
                        DriftStatus.DRIFT_DETECTED ->
                            "แจ้งเตือน ML Drift (${String.format("%.2f", report.driftScore)}) — แนะนำให้ผู้ใช้พิจารณา Rollback ด้วยตนเอง"
                        DriftStatus.WARNING ->
                            "เฝ้าระวัง Drift (${String.format("%.2f", report.driftScore)}): ${report.driftNotes}"
                        DriftStatus.HEALTHY ->
                            "ตรวจสอบโมเดลแล้ว: สถานะปกติ (Score ${String.format("%.2f", report.driftScore)})"
                    }
                }
                .onFailure {
                    _snackbarMessage.value = "ตรวจ Drift ไม่สำเร็จ: ${it.localizedMessage}"
                }
            _isMlBusy.value = false
        }
    }

    fun rollbackMlModel(targetModelId: String, reason: String? = null) {
        viewModelScope.launch {
            val baseUrl = integrationSettings.value.backendBaseUrl
            if (!backendClient.isValidHttpUrl(baseUrl)) return@launch
            _isMlBusy.value = true
            val token = credentialVault.getBackendToken()
            val instrument = _terminalState.value.selectedInstrument
            backendClient.rollbackMlModel(baseUrl, token, targetModelId, reason)
                .onSuccess { rolledBack ->
                    refreshMlModelsInternal(baseUrl, token, instrument)
                    _snackbarMessage.value = "Rollback โมเดลกลับไปยัง ${rolledBack.algorithm} (${rolledBack.modelId.take(8)}) สำเร็จแล้ว"
                }
                .onFailure {
                    _snackbarMessage.value = "Rollback โมเดลไม่สำเร็จ: ${it.localizedMessage}"
                }
            _isMlBusy.value = false
        }
    }

    // --- Execution Reconciliation & Lifecycle Audit (Phase 5) ---

    fun reconcileBackendOrders(orderId: String? = null) {
        viewModelScope.launch {
            if (practiceSession.value.connectionMode == PracticeConnectionMode.IQ_OPTION_DIRECT &&
                pendingIqTrades.isNotEmpty()
            ) {
                _terminalState.update { it.copy(isReconciling = true) }
                var settledCount = 0
                val targets = pendingIqTrades.values.toList().filter { meta ->
                    orderId == null || meta.localTradeId == orderId || meta.brokerOrderId == orderId
                }
                for (meta in targets) {
                    val res = iqOptionClient.queryOptionResult(meta.brokerOrderId, meta.amount, meta.entryPrice).getOrNull()
                    if (res != null && settleIqOptionTrade(meta, res)) {
                        settledCount++
                    }
                }
                val brokerNow = iqOptionClient.serverNowEpochSec()
                val expiredWaiting = targets.count {
                    it.expiresAtSec <= brokerNow && pendingIqTrades.containsKey(it.localTradeId)
                }
                val stillOpen = targets.count {
                    it.expiresAtSec > brokerNow && pendingIqTrades.containsKey(it.localTradeId)
                }
                _terminalState.update {
                    it.copy(
                        isReconciling = false,
                        unresolvedOrdersCount = pendingIqTrades.size
                    )
                }
                _snackbarMessage.value = when {
                    settledCount > 0 ->
                        "ตรวจสอบและปิดบัญชี IQ Option Practice แล้ว $settledCount รายการ"
                    targets.isEmpty() ->
                        "ไม่พบออเดอร์ IQ Option Practice ที่ตรงกับหมายเลขที่ระบุ"
                    expiredWaiting > 0 ->
                        "หมดอายุแล้ว $expiredWaiting รายการ แต่ Broker ยังไม่ยืนยันผล — คงสถานะ UNKNOWN/PENDING และรอตรวจซ้ำ"
                    stillOpen > 0 ->
                        "ยังมีสัญญาเปิดอยู่ $stillOpen รายการ — รอเวลาหมดอายุตาม Broker"
                    else ->
                        "ยังไม่มีผล Settlement ที่ยืนยันได้ — คงรายการไว้เพื่อ Reconciliation"
                }
                return@launch
            }

            val baseUrl = integrationSettings.value.backendBaseUrl
            if (!backendClient.isValidHttpUrl(baseUrl)) {
                _snackbarMessage.value = "กรุณาเชื่อมต่อ FastAPI Backend ก่อนทำ Reconciliation"
                return@launch
            }
            _terminalState.update { it.copy(isReconciling = true) }
            val token = credentialVault.getBackendToken()
            appendTerminalLog(TerminalLogLevel.INFO, "RECONCILE", "Starting broker reconciliation")
            backendClient.reconcileOrders(baseUrl, token, orderId)
                .onSuccess { summary ->
                    refreshBackendExecutionState(baseUrl, token)
                    appendTerminalLog(
                        if (summary.unknownCount > 0 || summary.pendingCount > 0) TerminalLogLevel.WARNING else TerminalLogLevel.INFO,
                        "RECONCILE",
                        "Checked ${summary.checkedCount}; settled ${summary.settledCount}; pending ${summary.pendingCount}; unknown ${summary.unknownCount}; failed ${summary.failedCount}"
                    )
                    _snackbarMessage.value = summary.message.ifBlank {
                        "ตรวจสอบออเดอร์ ${summary.checkedCount} รายการ: ปิดบัญชี ${summary.settledCount} รายการ"
                    }
                }
                .onFailure {
                    appendTerminalLog(TerminalLogLevel.ERROR, "RECONCILE", "Reconciliation failed: ${it.localizedMessage}")
                    _snackbarMessage.value = "Reconciliation ไม่สำเร็จ: ${it.localizedMessage}"
                }
            _terminalState.update { it.copy(isReconciling = false) }
        }
    }

    private fun resumePendingIqSettlementWatchers() {
        if (!iqOptionClient.isConnected) return
        pendingIqTrades.values.forEach(::startIqOptionSettlementWatcher)
    }

    private fun startIqOptionSettlementWatcher(meta: PendingIqTradeMeta) {
        if (!iqOptionClient.isConnected || !pendingIqTrades.containsKey(meta.localTradeId)) return
        if (iqSettlementWatchJobs.containsKey(meta.localTradeId)) return

        val job = viewModelScope.launch {
            try {
                watchIqOptionSettlement(meta)
            } finally {
                iqSettlementWatchJobs.remove(meta.localTradeId)
            }
        }
        val existing = iqSettlementWatchJobs.putIfAbsent(meta.localTradeId, job)
        if (existing != null) job.cancel()
    }

    private suspend fun watchIqOptionSettlement(meta: PendingIqTradeMeta) {
        // Use the broker-adjusted clock used to calculate the submitted expiry.
        // Do not query the broker repeatedly while the contract is still running.
        val brokerNowSec = iqOptionClient.serverNowEpochSec()
        val secondsUntilExpiry = (meta.expiresAtSec - brokerNowSec).coerceAtLeast(0L)
        val waitUntilExpiryMs = secondsUntilExpiry * 1_000L + 750L

        if (waitUntilExpiryMs > 0L) {
            delay(waitUntilExpiryMs)
        }
        if (!pendingIqTrades.containsKey(meta.localTradeId)) return

        // First result request is made just after the broker-calculated expiry.
        // If settlement is not ready yet, retry by the same broker Order ID.
        // Settlement publication can lag the scheduled expiry. Keep polling
        // the same broker ID for up to five minutes; never resubmit the order.
        repeat(60) { attempt ->
            if (!pendingIqTrades.containsKey(meta.localTradeId)) return
            if (attempt > 0) delay(5_000L)

            val result = iqOptionClient.queryOptionResult(
                meta.brokerOrderId,
                meta.amount,
                meta.entryPrice
            ).getOrNull()

            if (result != null) {
                settleIqOptionTrade(meta, result)
                return
            }
        }

        // Keep the SQLite recovery marker and pending order intact. A later
        // reconnect/manual reconciliation can query this exact broker Order ID.
        appendTerminalLog(
            TerminalLogLevel.WARNING,
            "SETTLEMENT_PENDING",
            "No confirmed settlement after expiry for broker_id=${meta.brokerOrderId}; retained for reconciliation"
        )
    }

    private suspend fun settleIqOptionTrade(meta: PendingIqTradeMeta, settlement: IqOptionSettlement): Boolean {
        if (pendingIqTrades[meta.localTradeId] != meta) return false

        val typeMatches = settlement.brokerOptionTypeId == 1
        val expiryMatches = settlement.brokerExpiryEpochSec == meta.expiresAtSec
        val verificationState = when {
            settlement.brokerOptionTypeId != null && !typeMatches -> "MISMATCH"
            settlement.brokerExpiryEpochSec != null && !expiryMatches -> "MISMATCH"
            settlement.brokerOptionTypeId == 1 && expiryMatches -> "VERIFIED"
            else -> "UNVERIFIED"
        }
        appendTerminalLog(
            if (verificationState == "MISMATCH") TerminalLogLevel.ERROR else TerminalLogLevel.INFO,
            "BROKER_SETTLEMENT",
            "broker_id=${meta.brokerOrderId}, verification=$verificationState, broker_option_type_id=${settlement.brokerOptionTypeId ?: "NOT_PROVIDED"}, expected_option_type_id=1, broker_expiry=${settlement.brokerExpiryEpochSec ?: "NOT_PROVIDED"}, submitted_expiry=${meta.expiresAtSec}, pnl=${settlement.pnl}"
        )
        // A broker metadata contradiction must never finalize the local trade.
        // Keep it unresolved so the operator can reconcile it after investigation.
        if (verificationState == "MISMATCH") {
            _terminalState.update {
                it.copy(
                    unresolvedOrdersCount = pendingIqTrades.size,
                    lastOrderLifecycleState = OrderLifecycleState.UNKNOWN,
                    executionStage = ExecutionStage.IDLE,
                    lastOrderFeedback = "พบข้อมูลสัญญาไม่ตรงกับคำสั่ง #${meta.brokerOrderId} — คงสถานะรอตรวจสอบ"
                )
            }
            _snackbarMessage.value = _terminalState.value.lastOrderFeedback
            return false
        }
        // Claim this in-memory item first to prevent event/query races, but retain
        // the durable SQLite recovery row until the local journal is safely settled.
        if (!pendingIqTrades.remove(meta.localTradeId, meta)) return false

        val finalStatus = when {
            settlement.isDraw -> TradeStatus.DRAW
            settlement.won -> TradeStatus.WON
            else -> TradeStatus.LOST
        }
        val journalResult = localRepository.settleTrade(meta.localTradeId, settlement.exitPrice, finalStatus, settlement.pnl)
        if (journalResult.isFailure) {
            pendingIqTrades[meta.localTradeId] = meta
            appendTerminalLog(TerminalLogLevel.ERROR, "PENDING_PERSIST", "Could not persist settlement for #${meta.brokerOrderId}; recovery marker retained: ${journalResult.exceptionOrNull()?.localizedMessage}")
            return false
        }

        val refreshedBal = iqOptionClient.refreshPracticeBalance().getOrNull()?.amount
            ?: (currentBalance() + settlement.pnl).coerceAtLeast(0.0)
        updateProfileAndDailySummary(
            pnl = settlement.pnl,
            won = settlement.won && !settlement.isDraw,
            isDraw = settlement.isDraw,
            overrideBalance = refreshedBal
        )
        localRepository.removePendingIqPracticeOrder(meta.localTradeId)
            .onFailure {
                appendTerminalLog(TerminalLogLevel.ERROR, "PENDING_PERSIST", "Settlement journal saved but recovery row cleanup failed for #${meta.brokerOrderId}: ${it.localizedMessage}")
            }

        _livePracticeSession.update {
            it?.copy(
                practiceBalance = refreshedBal,
                statusDetail = "IQ Option Practice อัปเดตยอดคงเหลือ $${format2(refreshedBal)}"
            )
        }
        if (!settlement.won && !settlement.isDraw) {
            _terminalState.update { it.copy(lastLossTimestampMillis = System.currentTimeMillis()) }
        }
        _terminalState.update {
            it.copy(
                unresolvedOrdersCount = pendingIqTrades.size,
                lastOrderLifecycleState = OrderLifecycleState.SETTLED,
                executionStage = ExecutionStage.IDLE,
                lastOrderFeedback = when {
                    settlement.isDraw -> "ปิดออเดอร์ IQ Option #${meta.brokerOrderId} เสมอ (DRAW)"
                    settlement.won -> "ปิดออเดอร์ IQ Option #${meta.brokerOrderId} ชนะ +${format2(settlement.pnl)}"
                    else -> "ปิดออเดอร์ IQ Option #${meta.brokerOrderId} ขาดทุน -${format2(meta.amount)}"
                }
            )
        }
        _snackbarMessage.value = _terminalState.value.lastOrderFeedback
        val badge = when {
            settlement.isDraw -> "DRAW"
            settlement.won -> "WON (+${format2(settlement.pnl)})"
            else -> "LOST (-${format2(meta.amount)})"
        }
        dispatchAlerts(
            isTradeResult = true,
            title = "IQ OPTION SETTLED • $badge",
            lines = listOf(
                "${meta.instrument} ${meta.direction.name} #${meta.brokerOrderId}: ${formatPrice(settlement.entryPrice)} -> ${formatPrice(settlement.exitPrice)}",
                "Practice Balance: ${format2(refreshedBal)}"
            )
        )
        return true
    }

    fun loadOrderLifecycleEvents(orderId: String) {
        viewModelScope.launch {
            val baseUrl = integrationSettings.value.backendBaseUrl
            if (!backendClient.isValidHttpUrl(baseUrl)) return@launch
            val token = credentialVault.getBackendToken()
            backendClient.fetchOrderLifecycleEvents(baseUrl, token, orderId)
                .onSuccess { events -> _selectedOrderEvents.value = events }
                .onFailure { _selectedOrderEvents.value = emptyList() }
        }
    }

    fun clearSelectedOrderEvents() {
        _selectedOrderEvents.value = emptyList()
    }

    private suspend fun refreshBackendExecutionState(baseUrl: String, token: String?) {
        // Prefer the backend's aggregate count; the orders list is a fallback.
        // Never max() a newly fetched count with the old UI value, because that
        // prevents the unresolved badge from returning to zero after settlement.
        val authoritativeCount = backendClient.fetchTradingState(baseUrl, token)
            .getOrNull()?.unresolved_orders_count
        val orders = backendClient.fetchBackendOrders(baseUrl, token, limit = 30).getOrNull()
        if (orders != null) {
            _backendOrders.value = orders
        }
        val refreshedCount = authoritativeCount ?: orders?.count { it.requiresReconciliation }
        if (refreshedCount != null) {
            _terminalState.update { it.copy(unresolvedOrdersCount = refreshedCount) }
        }
    }

    // --- 8-Module Strategy Selector (Phase 6) ---

    fun refreshStrategyModules() {
        viewModelScope.launch {
            _terminalState.update { it.copy(isStrategyBusy = true) }
            val state = _terminalState.value
            val baseUrl = integrationSettings.value.backendBaseUrl
            val token = credentialVault.getBackendToken()
            val remoteReport = if (_backendHealth.value.connected && backendClient.isValidHttpUrl(baseUrl)) {
                backendClient.fetchStrategyModules(
                    baseUrl = baseUrl,
                    bearerToken = token,
                    instrument = state.selectedInstrument,
                    timeframe = state.selectedTimeframe.code,
                    userId = currentUserId
                ).getOrNull()
            } else {
                null
            }

            val finalReport = remoteReport ?: LocalStrategySelectorEngine.evaluate(
                candles = state.candles,
                currentRegime = state.technicalSnapshot?.regime ?: MarketRegime.SIDEWAYS,
                settledTrades = currentTrades(),
                autoSelect = state.autoSelectStrategy,
                pinnedStrategyId = state.pinnedStrategyId
            )

            _terminalState.update {
                it.copy(
                    strategyReport = finalReport,
                    autoSelectStrategy = finalReport.autoSelected,
                    isStrategyBusy = false
                )
            }
        }
    }

    fun selectStrategyModule(strategyId: String?, autoSelect: Boolean) {
        viewModelScope.launch {
            _terminalState.update {
                it.copy(
                    isStrategyBusy = true,
                    autoSelectStrategy = autoSelect,
                    pinnedStrategyId = if (autoSelect) null else strategyId
                )
            }
            val state = _terminalState.value
            val baseUrl = integrationSettings.value.backendBaseUrl
            val token = credentialVault.getBackendToken()
            val remoteReport = if (_backendHealth.value.connected && backendClient.isValidHttpUrl(baseUrl)) {
                backendClient.selectStrategyModule(
                    baseUrl = baseUrl,
                    bearerToken = token,
                    strategyId = strategyId,
                    autoSelect = autoSelect,
                    instrument = state.selectedInstrument,
                    timeframe = state.selectedTimeframe.code,
                    userId = currentUserId
                ).getOrNull()
            } else {
                null
            }

            val finalReport = remoteReport ?: LocalStrategySelectorEngine.evaluate(
                candles = state.candles,
                currentRegime = state.technicalSnapshot?.regime ?: MarketRegime.SIDEWAYS,
                settledTrades = currentTrades(),
                autoSelect = autoSelect,
                pinnedStrategyId = if (autoSelect) null else strategyId
            )

            _terminalState.update {
                it.copy(
                    strategyReport = finalReport,
                    autoSelectStrategy = finalReport.autoSelected,
                    pinnedStrategyId = if (finalReport.autoSelected) null else finalReport.selectedStrategyId,
                    isStrategyBusy = false
                )
            }

            val chosenModule = finalReport.strategies.firstOrNull { it.selected }
            if (chosenModule != null) {
                val existing = activeStrategy()
                val updated = chosenModule.defaultConfig.copy(
                    id = existing.id,
                    userId = currentUserId,
                    instrument = state.selectedInstrument,
                    timeframe = state.selectedTimeframe.code,
                    tradeAmount = existing.tradeAmount.coerceIn(1.0, currentRiskPolicy().maxTradeAmount),
                    expirySeconds = existing.expirySeconds,
                    active = true
                )
                saveStrategyConfig(updated)
            }
        }
    }

    // --- Strategy, Risk & Backend Sync ---

    fun toggleAutoTrade(enabled: Boolean) {
        viewModelScope.launch {
            val policy = currentRiskPolicy()
            if (enabled && _backendHealth.value.connectorName.contains("cripsy", ignoreCase = true)) {
                _snackbarMessage.value = "Cripsy Phase C1 อนุญาตเฉพาะ Manual Classic Binary — ไม่อนุญาตเปิด Auto Trade"
                return@launch
            }
            if (enabled && policy.emergencyStopped) {
                _snackbarMessage.value = "กรุณาปลดล็อก Emergency Stop ก่อนเปิด Auto-Trade"
                return@launch
            }
            val updated = policy.copy(autoTradeEnabled = enabled)
            localRepository.saveRiskPolicy(updated)
                .onSuccess {
                    syncRiskToBackendIfConnected(updated)
                    _snackbarMessage.value = if (enabled) "เปิดระบบเทรดอัตโนมัติ (SIMULATION)" else "ปิดระบบเทรดอัตโนมัติแล้ว"
                }
                .onFailure {
                    _snackbarMessage.value = "บันทึกสถานะ Auto-Trade ลง SQLite ไม่สำเร็จ: ${it.localizedMessage}"
                }
        }
    }

    fun triggerEmergencyStop() {
        appendTerminalLog(TerminalLogLevel.ERROR, "RISK", "EMERGENCY STOP requested by user")
        viewModelScope.launch {
            val policy = currentRiskPolicy()
            val updated = policy.copy(emergencyStopped = true, autoTradeEnabled = false)
            localRepository.saveRiskPolicy(updated)
            val baseUrl = integrationSettings.value.backendBaseUrl
            if (backendClient.isValidHttpUrl(baseUrl)) {
                backendClient.syncEmergencyStop(baseUrl, credentialVault.getBackendToken(), stopped = true)
            }
            _snackbarMessage.value = "EMERGENCY STOP ทำงานแล้ว — ระงับคำสั่งซื้อขายทั้งหมด"
            dispatchAlerts(
                isRiskAlert = true,
                title = "EMERGENCY STOP ACTIVATED",
                lines = listOf("ผู้ใช้สั่งหยุดฉุกเฉินผ่าน Mobile Terminal — ระงับคำสั่งซื้อขายทั้งหมดทันที")
            )
        }
    }

    fun resetEmergencyStop() {
        appendTerminalLog(TerminalLogLevel.WARNING, "RISK", "Emergency Stop reset requested; Auto-Trade remains disabled")
        viewModelScope.launch {
            val policy = currentRiskPolicy()
            val updated = policy.copy(emergencyStopped = false)
            localRepository.saveRiskPolicy(updated)
            val baseUrl = integrationSettings.value.backendBaseUrl
            if (backendClient.isValidHttpUrl(baseUrl)) {
                backendClient.syncEmergencyStop(baseUrl, credentialVault.getBackendToken(), stopped = false)
            }
            _snackbarMessage.value = "ปลดล็อก Emergency Stop แล้ว (Auto-Trade ยังคงปิดอยู่)"
        }
    }

    fun saveStrategyConfig(strategy: StrategyConfig) {
        viewModelScope.launch {
            val baseUrl = integrationSettings.value.backendBaseUrl
            if (backendClient.isValidHttpUrl(baseUrl)) {
                backendClient.syncStrategy(baseUrl, credentialVault.getBackendToken(), strategy)
            }
            localRepository.saveStrategy(strategy)
                .onSuccess {
                    _snackbarMessage.value = "บันทึกกลยุทธ์ '${strategy.name}' ลง SQLite แล้ว"
                }
                .onFailure {
                    _snackbarMessage.value = "บันทึกกลยุทธ์ไม่สำเร็จ: ${it.localizedMessage}"
                }
        }
    }

    fun saveRiskPolicyConfig(policy: RiskPolicy) {
        viewModelScope.launch {
            syncRiskToBackendIfConnected(policy)
            localRepository.saveRiskPolicy(policy)
                .onSuccess {
                    _snackbarMessage.value = "บันทึกนโยบาย Risk Management ลง SQLite แล้ว"
                }
                .onFailure {
                    _snackbarMessage.value = "บันทึกนโยบาย Risk ไม่สำเร็จ: ${it.localizedMessage}"
                }
        }
    }

    private suspend fun syncRiskToBackendIfConnected(policy: RiskPolicy) {
        val baseUrl = integrationSettings.value.backendBaseUrl
        if (backendClient.isValidHttpUrl(baseUrl)) {
            backendClient.syncRiskPolicy(baseUrl, credentialVault.getBackendToken(), policy)
        }
    }

    fun switchExecutionMode(targetMode: ExecutionMode, explicitLiveConfirmation: Boolean = false) {
        viewModelScope.launch {
            if (targetMode == ExecutionMode.LIVE) {
                val gateReport = LiveReadinessEvaluator.evaluateLocal(
                    backendHealth = _backendHealth.value,
                    riskPolicy = currentRiskPolicy(),
                    settings = integrationSettings.value,
                    dataQuality = _terminalState.value.dataQuality
                        ?: DataQualitySummary(valid = false, reason = "ไม่มีข้อมูลตลาด"),
                    unresolvedOrdersCount = _terminalState.value.unresolvedOrdersCount,
                    currentMode = currentExecutionMode(),
                    ownerConfirmed = explicitLiveConfirmation
                )
                if (!gateReport.prerequisitesReady) {
                    _snackbarMessage.value = "โหมด LIVE ถูกล็อก: ${gateReport.blockingReasons.firstOrNull() ?: "ยังไม่ผ่าน Live Readiness Gate"}"
                    return@launch
                }
                if (!explicitLiveConfirmation) {
                    _snackbarMessage.value = "กรุณายืนยันผ่านกล่อง Live Readiness 2 ขั้นตอนก่อนเปิดโหมด LIVE"
                    return@launch
                }
            }
            val baseUrl = integrationSettings.value.backendBaseUrl
            if (backendClient.isValidHttpUrl(baseUrl) && _backendHealth.value.connected) {
                val res = backendClient.switchMode(
                    baseUrl = baseUrl,
                    bearerToken = credentialVault.getBackendToken(),
                    mode = targetMode,
                    explicitLiveConfirmation = explicitLiveConfirmation
                )
                if (res.isFailure) {
                    _snackbarMessage.value = "Backend ปฏิเสธการสลับโหมด: ${res.exceptionOrNull()?.localizedMessage}"
                    return@launch
                }
            }
            localRepository.updateUserBalanceAndMode(currentUserId, currentBalance(), targetMode, markSavedTimestamp = true)
                .onSuccess { _snackbarMessage.value = "สลับโหมดเป็น ${targetMode.label} แล้ว" }
        }
    }

    // --- Phase 8: Performance Mode Filter, Backtesting & System Diagnostics ---

    fun setAnalyticsModeFilter(mode: String) {
        _analyticsModeFilter.value = mode
        viewModelScope.launch {
            val baseUrl = integrationSettings.value.backendBaseUrl
            if (_backendHealth.value.connected && backendClient.isValidHttpUrl(baseUrl)) {
                backendClient.fetchTradingPerformance(baseUrl, credentialVault.getBackendToken(), mode)
            }
        }
    }

    fun runWalkForwardBacktest(
        instrument: String,
        timeframe: Timeframe,
        strategyId: String,
        stakeAmount: Double,
        lookbackBars: Int = 360
    ) {
        viewModelScope.launch {
            _isBacktestBusy.value = true
            val baseUrl = integrationSettings.value.backendBaseUrl
            val token = credentialVault.getBackendToken()
            val clampedBars = lookbackBars.coerceIn(60, 1000)
            if (_backendHealth.value.connected && backendClient.isValidHttpUrl(baseUrl)) {
                val remote = backendClient.runBacktest(
                    baseUrl = baseUrl,
                    bearerToken = token,
                    instrument = instrument,
                    timeframe = timeframe.code,
                    strategyId = strategyId,
                    stakeAmount = stakeAmount,
                    lookbackBars = clampedBars
                )
                if (remote.isSuccess) {
                    _backtestReport.value = remote.getOrNull()
                    _isBacktestBusy.value = false
                    _snackbarMessage.value = "รัน Walk-Forward Backtest (FastAPI, $clampedBars แท่ง) เสร็จสิ้น"
                    return@launch
                }
            }

            val localCandles = if (_terminalState.value.selectedInstrument == instrument &&
                _terminalState.value.selectedTimeframe == timeframe &&
                _terminalState.value.candles.size >= 80
            ) {
                _terminalState.value.candles.takeLast(clampedBars)
            } else {
                simEngine.generateInitialCandles(instrument, timeframe.defaultExpirySec, clampedBars)
            }
            val spec = SUPPORTED_INSTRUMENTS.firstOrNull { it.symbol == instrument } ?: SUPPORTED_INSTRUMENTS.first()
            LocalBacktestEngine.runBacktest(
                candles = localCandles,
                instrument = instrument,
                timeframe = timeframe.code,
                strategyId = strategyId,
                stakeAmount = stakeAmount,
                payoutRate = spec.payoutRate
            ).onSuccess { report ->
                _backtestReport.value = report
                _snackbarMessage.value = "รัน Backtest บนข้อมูล Local SQLite (${report.totalTrades} ไม้) เสร็จสิ้น"
            }.onFailure { err ->
                _snackbarMessage.value = "Backtest ไม่สำเร็จ: ${err.localizedMessage}"
            }
            _isBacktestBusy.value = false
        }
    }

    fun runSystemDiagnostics() {
        viewModelScope.launch {
            _isDiagnosticsBusy.value = true
            val vaultOk = credentialVault.verifyKeystoreReady()
            val term = _terminalState.value
            val dq = term.dataQuality ?: MultiTimeframeLocalEngine.inspectDataQuality(term.candles)
            val localReport = SystemDiagnosticsRunner.runLocalDiagnostics(
                dbStats = databaseStats.value,
                candles = term.candles,
                dataQuality = dq,
                riskPolicy = currentRiskPolicy(),
                backendHealth = _backendHealth.value,
                wsState = term.wsState,
                settings = integrationSettings.value,
                activeMlModel = _activeMlModel.value,
                unresolvedOrdersCount = term.unresolvedOrdersCount,
                currentMode = currentExecutionMode(),
                vaultRoundTripOk = vaultOk
            )

            val baseUrl = integrationSettings.value.backendBaseUrl
            val finalReport = if (_backendHealth.value.connected && backendClient.isValidHttpUrl(baseUrl)) {
                val remote = backendClient.fetchSystemDiagnostics(
                    baseUrl = baseUrl,
                    bearerToken = credentialVault.getBackendToken(),
                    instrument = term.selectedInstrument,
                    timeframe = term.selectedTimeframe.code
                ).getOrNull()
                if (remote != null) {
                    val localOnly = localReport.checks.filter { it.checkId in setOf("local_sqlite", "keystore_vault", "risk_fail_closed") }
                    val mergedChecks = localOnly + remote.checks.filterNot { r -> localOnly.any { it.checkId == r.checkId } }
                    val overall = when {
                        mergedChecks.any { it.status == DiagnosticCheckStatus.FAIL } -> DiagnosticCheckStatus.FAIL
                        mergedChecks.any { it.status == DiagnosticCheckStatus.WARN } -> DiagnosticCheckStatus.WARN
                        else -> DiagnosticCheckStatus.PASS
                    }
                    remote.copy(overallStatus = overall, checks = mergedChecks)
                } else {
                    localReport
                }
            } else {
                localReport
            }

            _diagnosticsReport.value = finalReport
            _isDiagnosticsBusy.value = false
            _snackbarMessage.value = "ตรวจ System Diagnostics เสร็จสิ้น: ${finalReport.overallStatus.label}"
        }
    }

    fun runBrokerDryRun() {
        viewModelScope.launch {
            _isDryRunBusy.value = true
            val term = _terminalState.value
            val baseUrl = integrationSettings.value.backendBaseUrl
            val token = credentialVault.getBackendToken()
            val report = if (_backendHealth.value.connected && backendClient.isValidHttpUrl(baseUrl)) {
                backendClient.runBrokerDryRun(
                    baseUrl = baseUrl,
                    bearerToken = token,
                    instrument = term.selectedInstrument
                ).getOrElse { err ->
                    BrokerDryRunReport(
                        connectorName = _backendHealth.value.connectorName,
                        connected = false,
                        dryRunPassed = false,
                        liveAuthorized = false,
                        simulationLocked = true,
                        latencyMs = 0.0,
                        marketPrice = term.candles.lastOrNull()?.close ?: 0.0,
                        balance = currentBalance(),
                        capabilities = _backendHealth.value.supportedCapabilities,
                        statusDetail = "Broker Dry-Run ไม่สำเร็จ (SIM Locked): ${SecretRedactor.redact(err.localizedMessage, token)}"
                    )
                }
            } else {
                BrokerDryRunReport(
                    connectorName = "Local Simulation Engine",
                    connected = false,
                    dryRunPassed = term.candles.isNotEmpty(),
                    liveAuthorized = false,
                    simulationLocked = true,
                    latencyMs = 1.0,
                    marketPrice = term.candles.lastOrNull()?.close ?: 0.0,
                    balance = currentBalance(),
                    capabilities = listOf("SIMULATION_STREAM", "TECHNICAL_ANALYSIS", "PAPER_ORDERS"),
                    statusDetail = "Local Simulation Engine พร้อมทำงานแบบ Non-Executing • ยังไม่ได้เชื่อมต่อ Remote Broker และล็อกที่ SIMULATION"
                )
            }
            _brokerDryRunReport.value = report
            _isDryRunBusy.value = false
            _snackbarMessage.value = if (report.dryRunPassed) {
                "Broker Dry-Run ผ่าน (${report.connectorName} • ${String.format("%.1f", report.latencyMs)}ms • SIM Locked)"
            } else {
                "Broker Dry-Run ไม่ผ่าน — คงโหมด SIMULATION ไว้ปลอดภัย"
            }
        }
    }

    fun resetSimulationBalance() {
        viewModelScope.launch {
            localRepository.updateUserBalanceAndMode(currentUserId, 10000.0, ExecutionMode.SIMULATION, markSavedTimestamp = true)
                .onSuccess {
                    _livePracticeSession.update { it?.copy(practiceBalance = 10000.0) }
                    _snackbarMessage.value = "รีเซ็ตยอด Simulation Balance ใน SQLite เป็น $10,000.00 แล้ว"
                }
        }
    }

    // --- Dual-Mode Practice Account Sign-In & Selectable ML Model Controls ---

    fun clearAuthError() {
        _authError.value = null
    }

    fun selectActiveMlModel(modelId: String) {
        viewModelScope.launch {
            val cleanId = modelId.trim().ifBlank { LocalMlModelEngine.MODEL_XGB_ENSEMBLE }
            credentialVault.saveSelectedMlModelId(cleanId)
            val chosen = selectableMlModels.value.firstOrNull { it.modelId == cleanId }
            if (chosen?.origin == MlModelOrigin.FASTAPI_BACKEND && !chosen.isActiveOnBackend) {
                val baseUrl = integrationSettings.value.backendBaseUrl
                if (backendClient.isValidHttpUrl(baseUrl) && _backendHealth.value.connected) {
                    backendClient.promoteMlModel(baseUrl, credentialVault.getBackendToken(), cleanId)
                        .onSuccess {
                            refreshMlModelsInternal(baseUrl, credentialVault.getBackendToken(), _terminalState.value.selectedInstrument)
                        }
                }
            }
            val currentCandles = _terminalState.value.candles
            if (currentCandles.size >= 25) {
                applyAnalysis(currentCandles, _terminalState.value.streamTransport, null)
            }
            val label = chosen?.displayName ?: cleanId
            _snackbarMessage.value = "เปลี่ยนโมเดล ML สำหรับเทรด Practice เป็น $label แล้ว"
        }
    }

    fun signInPracticeAccount(
        email: String,
        password: String,
        displayName: String,
        connectionMode: PracticeConnectionMode,
        backendBaseUrl: String,
        backendWsUrl: String,
        backendToken: String?,
        rememberSession: Boolean,
        otpCode: String = ""
    ) {
        viewModelScope.launch {
            _authError.value = null
            val cleanEmail = email.trim()
            val cleanName = displayName.trim().ifBlank {
                cleanEmail.substringBefore("@").ifBlank { "Practice Trader" }
            }
            val cleanOtp = otpCode.trim()
            val pendingTfToken = _livePracticeSession.value?.twoFactorToken.orEmpty()
            val isCompleting2fa = pendingTfToken.isNotBlank() && cleanOtp.isNotBlank()

            val atIndex = cleanEmail.indexOf('@')
            if (atIndex <= 0 || cleanEmail.indexOf('.', atIndex) <= atIndex + 1) {
                _authError.value = "กรุณากรอกอีเมลบัญชี Practice ที่ถูกต้อง (เช่น trader@example.com)"
                return@launch
            }
            if (password.length < 4 && !isCompleting2fa) {
                _authError.value = "กรุณากรอกรหัสผ่านอย่างน้อย 4 ตัวอักษร (เข้ารหัสด้วย Android Keystore AES-256)"
                return@launch
            }

            _isAuthBusy.value = true
            try {
                // Always lock execution mode to SIMULATION when signing into Practice
                localRepository.updateUserBalanceAndMode(
                    userId = currentUserId,
                    newBalance = currentBalance(),
                    mode = ExecutionMode.SIMULATION,
                    markSavedTimestamp = true
                )
                localRepository.updateDisplayName(currentUserId, cleanName)

                when (connectionMode) {
                    PracticeConnectionMode.IQ_OPTION_DIRECT -> {
                        val outcome = iqOptionClient.signInAndConnect(
                            email = cleanEmail,
                            password = password,
                            otpCode = cleanOtp,
                            twoFactorToken = pendingTfToken
                        )
                        when (outcome) {
                            is IqOptionAuthOutcome.RequiresTwoFactor -> {
                                _livePracticeSession.value = PracticeSessionState(
                                    isAuthenticated = false,
                                    email = cleanEmail,
                                    emailMasked = SecureCredentialVault.maskEmail(cleanEmail),
                                    displayName = cleanName,
                                    accountType = "PRACTICE",
                                    connectionMode = PracticeConnectionMode.IQ_OPTION_DIRECT,
                                    connected = false,
                                    connectorName = "IQ Option Practice (Real)",
                                    rememberSession = rememberSession,
                                    statusDetail = outcome.detail,
                                    requiresTwoFactor = true,
                                    twoFactorToken = outcome.twoFactorToken,
                                    twoFactorMethod = outcome.method
                                )
                                _authError.value = outcome.detail
                                _snackbarMessage.value = outcome.detail
                            }
                            is IqOptionAuthOutcome.Error -> {
                                _livePracticeSession.update {
                                    (it ?: PracticeSessionState()).copy(
                                        isAuthenticated = false,
                                        connected = false,
                                        connectionMode = PracticeConnectionMode.IQ_OPTION_DIRECT,
                                        statusDetail = outcome.message
                                    )
                                }
                                _authError.value = outcome.message
                                _snackbarMessage.value = outcome.message
                            }
                            is IqOptionAuthOutcome.Success -> {
                                val bal = outcome.balanceInfo
                                val statusMsg = "เชื่อมต่อ IQ Option Practice จริงแล้ว (Balance #${bal.balanceId} • ${bal.currency})"
                                credentialVault.savePracticeSession(
                                    authenticated = true,
                                    email = cleanEmail,
                                    password = password.takeIf { it.isNotBlank() },
                                    displayName = cleanName,
                                    connectionMode = PracticeConnectionMode.IQ_OPTION_DIRECT,
                                    rememberSession = rememberSession,
                                    connectorName = "IQ Option Practice (Real)",
                                    sessionId = outcome.sessionId,
                                    balance = bal.amount,
                                    statusDetail = statusMsg,
                                    balanceId = bal.balanceId,
                                    currency = bal.currency,
                                    iqSsid = outcome.ssid
                                )
                                localRepository.updateUserBalanceAndMode(
                                    userId = currentUserId,
                                    newBalance = bal.amount,
                                    mode = ExecutionMode.SIMULATION,
                                    markSavedTimestamp = true
                                )
                                _livePracticeSession.value = PracticeSessionState(
                                    isAuthenticated = true,
                                    email = cleanEmail,
                                    emailMasked = outcome.emailMasked,
                                    displayName = cleanName,
                                    accountType = "PRACTICE",
                                    connectionMode = PracticeConnectionMode.IQ_OPTION_DIRECT,
                                    connected = true,
                                    connectorName = "IQ Option Practice (Real)",
                                    practiceBalance = bal.amount,
                                    practiceBalanceId = bal.balanceId,
                                    currency = bal.currency,
                                    marketPrice = _terminalState.value.candles.lastOrNull()?.close ?: 0.0,
                                    latencyMs = outcome.latencyMs,
                                    rememberSession = rememberSession,
                                    statusDetail = statusMsg,
                                    sessionId = outcome.sessionId,
                                    hasSavedCredentials = rememberSession,
                                    requiresTwoFactor = false,
                                    twoFactorToken = "",
                                    twoFactorMethod = "",
                                    isRealBrokerSession = true
                                )
                                startMarketStream()
                                _snackbarMessage.value = "เชื่อมต่อ IQ Option Practice สำเร็จ! ยอดคงเหลือ ${bal.currency} ${format2(bal.amount)}"
                            }
                        }
                    }

                    PracticeConnectionMode.HYBRID_BACKEND -> {
                        val trimmedBaseUrl = backendBaseUrl.trim()
                        if (!backendClient.isValidHttpUrl(trimmedBaseUrl)) {
                            _authError.value = "กรุณาระบุ FastAPI Backend URL (http:// หรือ https://) สำหรับโหมด Hybrid"
                            _isAuthBusy.value = false
                            return@launch
                        }
                        val effectiveToken = backendToken?.takeIf { it.isNotBlank() }
                            ?: credentialVault.getBackendToken()
                        val willSendSecret = !effectiveToken.isNullOrBlank() || password.isNotBlank()
                        if (!backendClient.isSafeTokenTransport(trimmedBaseUrl, willSendSecret)) {
                            _authError.value = "คำเตือนความปลอดภัย: ต้องใช้ https:// เมื่อส่งรหัสผ่านหรือ Token ไปยังโฮสต์ภายนอก"
                            _isAuthBusy.value = false
                            return@launch
                        }

                        val existingCfg = integrationSettings.value
                        credentialVault.saveIntegrationSettings(
                            backendBaseUrl = trimmedBaseUrl,
                            backendWsUrl = backendWsUrl.trim(),
                            telegramChatId = existingCfg.telegramChatId,
                            notifyOnSignal = existingCfg.notifyOnSignal,
                            notifyOnTradeResult = existingCfg.notifyOnTradeResult,
                            notifyOnRiskStop = existingCfg.notifyOnRiskStop,
                            notifyDailySummary = existingCfg.notifyDailySummary,
                            newBackendToken = backendToken?.takeIf { it.isNotBlank() },
                            newTelegramBotToken = null,
                            enableLocalNotifications = existingCfg.enableLocalNotifications
                        )

                        val loginRes = backendClient.loginPracticeAccount(
                            baseUrl = trimmedBaseUrl,
                            bearerToken = effectiveToken,
                            email = cleanEmail,
                            password = password,
                            displayName = cleanName,
                            rememberSession = rememberSession,
                            otpCode = cleanOtp.takeIf { it.isNotBlank() },
                            twoFactorToken = pendingTfToken.takeIf { it.isNotBlank() }
                        )
                        if (loginRes.isSuccess) {
                            val session = loginRes.getOrThrow()
                            if (session.requiresTwoFactor) {
                                _livePracticeSession.value = session.copy(isAuthenticated = false, connected = false)
                                _authError.value = session.statusDetail.ifBlank { "กรุณากรอกรหัส 2FA จาก IQ Option" }
                                _snackbarMessage.value = _authError.value
                            } else {
                                val authedSession = session.copy(
                                    isAuthenticated = true,
                                    hasSavedCredentials = rememberSession
                                )
                                credentialVault.savePracticeSession(
                                    authenticated = true,
                                    email = cleanEmail,
                                    password = password.takeIf { it.isNotBlank() },
                                    displayName = cleanName,
                                    connectionMode = PracticeConnectionMode.HYBRID_BACKEND,
                                    rememberSession = rememberSession,
                                    connectorName = authedSession.connectorName,
                                    sessionId = authedSession.sessionId,
                                    balance = authedSession.practiceBalance,
                                    statusDetail = authedSession.statusDetail,
                                    balanceId = authedSession.practiceBalanceId,
                                    currency = authedSession.currency
                                )
                                localRepository.updateUserBalanceAndMode(
                                    userId = currentUserId,
                                    newBalance = authedSession.practiceBalance,
                                    mode = ExecutionMode.SIMULATION,
                                    markSavedTimestamp = true
                                )
                                _livePracticeSession.value = authedSession
                                _backendHealth.value = backendClient.checkHealth(trimmedBaseUrl, effectiveToken)
                                startMarketStream()
                                _snackbarMessage.value = "เชื่อมต่อบัญชี Practice (${authedSession.connectorName}) สำเร็จ"
                            }
                        } else {
                            val safeErr = SecretRedactor.redact(
                                loginRes.exceptionOrNull()?.localizedMessage,
                                effectiveToken,
                                password,
                                cleanOtp
                            ).ifBlank { "ไม่สามารถเชื่อมต่อ FastAPI Practice Backend ได้" }
                            _authError.value = safeErr
                            _snackbarMessage.value = safeErr
                        }
                    }

                    PracticeConnectionMode.STANDALONE_ON_DEVICE -> {
                        iqOptionClient.disconnect()
                        val localBalance = currentBalance()
                        val latestPrice = _terminalState.value.candles.lastOrNull()?.close ?: 1.0845
                        val sessionId = "sim-${UUID.randomUUID().toString().take(8)}"
                        val statusMsg = "บัญชี Practice บนเครื่องพร้อมทดสอบ (Room SQLite + On-Device ML)"
                        credentialVault.savePracticeSession(
                            authenticated = true,
                            email = cleanEmail,
                            password = password,
                            displayName = cleanName,
                            connectionMode = PracticeConnectionMode.STANDALONE_ON_DEVICE,
                            rememberSession = rememberSession,
                            connectorName = "Local On-Device Practice",
                            sessionId = sessionId,
                            balance = localBalance,
                            statusDetail = statusMsg
                        )
                        _livePracticeSession.value = PracticeSessionState(
                            isAuthenticated = true,
                            email = cleanEmail,
                            emailMasked = SecureCredentialVault.maskEmail(cleanEmail),
                            displayName = cleanName,
                            accountType = "PRACTICE",
                            connectionMode = PracticeConnectionMode.STANDALONE_ON_DEVICE,
                            connected = true,
                            connectorName = "Local On-Device Practice",
                            practiceBalance = localBalance,
                            marketPrice = latestPrice,
                            latencyMs = 1.2,
                            rememberSession = rememberSession,
                            statusDetail = statusMsg,
                            sessionId = sessionId,
                            hasSavedCredentials = rememberSession,
                            isRealBrokerSession = false
                        )
                        startMarketStream()
                        _snackbarMessage.value = "ลงชื่อเข้าใช้ Standalone Practice สำเร็จ (SIM Locked)"
                    }
                }
            } finally {
                _isAuthBusy.value = false
            }
        }
    }

    fun quickEnterStandalonePractice() {
        viewModelScope.launch {
            iqOptionClient.disconnect()
            _authError.value = null
            _isAuthBusy.value = true
            try {
                val existingEmail = practiceSession.value.email.ifBlank { "demo.practice@iqtrading.local" }
                val existingName = (profileState.value as? LocalUiState.Success)?.data?.displayName
                    ?.ifBlank { "Practice Demo" } ?: "Practice Demo"
                val localBalance = currentBalance()
                val latestPrice = _terminalState.value.candles.lastOrNull()?.close ?: 1.0845
                val sessionId = "demo-${UUID.randomUUID().toString().take(8)}"
                val statusMsg = "โหมดทดสอบ Practice บนเครื่องพร้อมใช้งานทันที (ไม่ต้องรัน Backend)"

                localRepository.updateUserBalanceAndMode(
                    userId = currentUserId,
                    newBalance = localBalance,
                    mode = ExecutionMode.SIMULATION,
                    markSavedTimestamp = true
                )
                credentialVault.savePracticeSession(
                    authenticated = true,
                    email = existingEmail,
                    password = null,
                    displayName = existingName,
                    connectionMode = PracticeConnectionMode.STANDALONE_ON_DEVICE,
                    rememberSession = true,
                    connectorName = "Local On-Device Practice",
                    sessionId = sessionId,
                    balance = localBalance,
                    statusDetail = statusMsg
                )
                _livePracticeSession.value = PracticeSessionState(
                    isAuthenticated = true,
                    email = existingEmail,
                    emailMasked = SecureCredentialVault.maskEmail(existingEmail),
                    displayName = existingName,
                    accountType = "PRACTICE",
                    connectionMode = PracticeConnectionMode.STANDALONE_ON_DEVICE,
                    connected = true,
                    connectorName = "Local On-Device Practice",
                    practiceBalance = localBalance,
                    marketPrice = latestPrice,
                    latencyMs = 1.0,
                    rememberSession = true,
                    statusDetail = statusMsg,
                    sessionId = sessionId,
                    hasSavedCredentials = practiceSession.value.hasSavedCredentials,
                    isRealBrokerSession = false
                )
                startMarketStream()
                _snackbarMessage.value = "เข้าสู่โหมดทดสอบ Practice บนเครื่องแล้ว (SIMULATION Locked)"
            } finally {
                _isAuthBusy.value = false
            }
        }
    }

    fun syncPracticeBalance() {
        viewModelScope.launch {
            _isAuthBusy.value = true
            try {
                val current = practiceSession.value
                when (current.connectionMode) {
                    PracticeConnectionMode.IQ_OPTION_DIRECT -> {
                        if (!iqOptionClient.isConnected) {
                            val savedSsid = credentialVault.getIqOptionSsid()
                            val savedPass = credentialVault.getPracticePassword()
                            val reconn = iqOptionClient.reconnectWithSavedCredentials(savedSsid, current.email, savedPass)
                            if (reconn !is IqOptionAuthOutcome.Success) {
                                val msg = when (reconn) {
                                    is IqOptionAuthOutcome.Error -> reconn.message
                                    is IqOptionAuthOutcome.RequiresTwoFactor -> reconn.detail
                                    else -> "กรุณาลงชื่อเข้าใช้ IQ Option ใหม่"
                                }
                                _snackbarMessage.value = msg
                                return@launch
                            }
                        }
                        iqOptionClient.refreshPracticeBalance()
                            .onSuccess { info ->
                                localRepository.updateUserBalanceAndMode(
                                    userId = currentUserId,
                                    newBalance = info.amount,
                                    mode = ExecutionMode.SIMULATION,
                                    markSavedTimestamp = true
                                )
                                _livePracticeSession.update {
                                    (it ?: current).copy(
                                        connected = true,
                                        practiceBalance = info.amount,
                                        practiceBalanceId = info.balanceId,
                                        currency = info.currency,
                                        isRealBrokerSession = true,
                                        statusDetail = "ซิงค์ยอด IQ Option Practice #${info.balanceId} แล้ว"
                                    )
                                }
                                _snackbarMessage.value = "ซิงค์ยอด Practice จริงแล้ว: ${info.currency} ${format2(info.amount)}"
                            }
                            .onFailure { err ->
                                _snackbarMessage.value = "ซิงค์ยอดไม่สำเร็จ: ${err.localizedMessage}"
                            }
                    }
                    PracticeConnectionMode.HYBRID_BACKEND -> {
                        testPracticeConnection()
                    }
                    PracticeConnectionMode.STANDALONE_ON_DEVICE -> {
                        _snackbarMessage.value = "Standalone Sim ใช้ยอดบนเครื่อง: $${format2(currentBalance())}"
                    }
                }
            } finally {
                _isAuthBusy.value = false
            }
        }
    }

    fun testPracticeConnection() {
        viewModelScope.launch {
            _isAuthBusy.value = true
            try {
                val current = practiceSession.value
                val baseUrl = integrationSettings.value.backendBaseUrl
                val token = credentialVault.getBackendToken()
                when (current.connectionMode) {
                    PracticeConnectionMode.IQ_OPTION_DIRECT -> {
                        if (iqOptionClient.isConnected) {
                            val balRes = iqOptionClient.refreshPracticeBalance()
                            if (balRes.isSuccess) {
                                val info = balRes.getOrThrow()
                                localRepository.updateUserBalanceAndMode(
                                    userId = currentUserId,
                                    newBalance = info.amount,
                                    mode = ExecutionMode.SIMULATION,
                                    markSavedTimestamp = true
                                )
                                _livePracticeSession.value = current.copy(
                                    connected = true,
                                    connectorName = "IQ Option Practice (Real)",
                                    practiceBalance = info.amount,
                                    practiceBalanceId = info.balanceId,
                                    currency = info.currency,
                                    isRealBrokerSession = true,
                                    statusDetail = "IQ Option Practice ออนไลน์ (ID #${info.balanceId})"
                                )
                                _snackbarMessage.value = "ทดสอบ IQ Option Practice ผ่าน (${info.currency} ${format2(info.amount)} • #${info.balanceId})"
                            } else {
                                _snackbarMessage.value = "ทดสอบ IQ Option Practice ไม่สำเร็จ: ${balRes.exceptionOrNull()?.localizedMessage}"
                            }
                        } else {
                            val reconn = iqOptionClient.reconnectWithSavedCredentials(
                                credentialVault.getIqOptionSsid(),
                                current.email,
                                credentialVault.getPracticePassword()
                            )
                            when (reconn) {
                                is IqOptionAuthOutcome.Success -> {
                                    localRepository.updateUserBalanceAndMode(
                                        userId = currentUserId,
                                        newBalance = reconn.balanceInfo.amount,
                                        mode = ExecutionMode.SIMULATION,
                                        markSavedTimestamp = true
                                    )
                                    _livePracticeSession.value = current.copy(
                                        connected = true,
                                        practiceBalance = reconn.balanceInfo.amount,
                                        practiceBalanceId = reconn.balanceInfo.balanceId,
                                        currency = reconn.balanceInfo.currency,
                                        latencyMs = reconn.latencyMs,
                                        isRealBrokerSession = true,
                                        statusDetail = "เชื่อมต่อ IQ Option Practice สำเร็จ (#${reconn.balanceInfo.balanceId})"
                                    )
                                    startMarketStream()
                                    _snackbarMessage.value = "เชื่อมต่อ IQ Option Practice สำเร็จ (${reconn.balanceInfo.currency} ${format2(reconn.balanceInfo.amount)})"
                                }
                                is IqOptionAuthOutcome.RequiresTwoFactor -> {
                                    _livePracticeSession.value = current.copy(
                                        connected = false,
                                        requiresTwoFactor = true,
                                        twoFactorToken = reconn.twoFactorToken,
                                        twoFactorMethod = reconn.method,
                                        statusDetail = reconn.detail
                                    )
                                    _snackbarMessage.value = reconn.detail
                                }
                                is IqOptionAuthOutcome.Error -> {
                                    _livePracticeSession.value = current.copy(connected = false, statusDetail = reconn.message)
                                    _snackbarMessage.value = reconn.message
                                }
                            }
                        }
                    }
                    PracticeConnectionMode.HYBRID_BACKEND -> {
                        if (backendClient.isValidHttpUrl(baseUrl)) {
                            val statusRes = backendClient.fetchPracticeStatus(
                                baseUrl = baseUrl,
                                bearerToken = token,
                                rawEmail = current.email,
                                displayName = current.displayName,
                                rememberSession = current.rememberSession
                            )
                            val resolved = if (statusRes.isSuccess && statusRes.getOrNull()?.connected == true) {
                                statusRes
                            } else {
                                val savedEmail = credentialVault.getPracticeEmail()
                                val savedPass = credentialVault.getPracticePassword()
                                if (!savedEmail.isNullOrBlank() && !savedPass.isNullOrBlank()) {
                                    backendClient.loginPracticeAccount(
                                        baseUrl = baseUrl,
                                        bearerToken = token,
                                        email = savedEmail,
                                        password = savedPass,
                                        displayName = current.displayName,
                                        rememberSession = current.rememberSession
                                    )
                                } else statusRes
                            }
                            resolved.onSuccess { refreshed ->
                                localRepository.updateUserBalanceAndMode(
                                    userId = currentUserId,
                                    newBalance = refreshed.practiceBalance,
                                    mode = ExecutionMode.SIMULATION,
                                    markSavedTimestamp = true
                                )
                                _livePracticeSession.value = refreshed.copy(
                                    isAuthenticated = current.isAuthenticated,
                                    hasSavedCredentials = current.hasSavedCredentials
                                )
                                _backendHealth.value = backendClient.checkHealth(baseUrl, token)
                                _snackbarMessage.value = "ทดสอบการเชื่อมต่อ Practice สำเร็จ: ${refreshed.connectorName} (${String.format("%.1f", refreshed.latencyMs)}ms)"
                            }.onFailure { err ->
                                val safeErr = SecretRedactor.redact(err.localizedMessage, token).ifBlank { "Backend offline" }
                                _snackbarMessage.value = "เชื่อมต่อ Hybrid Practice ไม่สำเร็จ: $safeErr"
                            }
                        } else {
                            _snackbarMessage.value = "กรุณาระบุ FastAPI Backend URL ก่อนทดสอบโหมด Hybrid"
                        }
                    }
                    PracticeConnectionMode.STANDALONE_ON_DEVICE -> {
                        val price = _terminalState.value.candles.lastOrNull()?.close ?: 1.0845
                        val bal = currentBalance()
                        _livePracticeSession.value = current.copy(
                            connected = true,
                            connectorName = "Local On-Device Practice",
                            practiceBalance = bal,
                            marketPrice = price,
                            latencyMs = 1.1,
                            statusDetail = "Room SQLite & On-Device ML พร้อมทดสอบ (${databaseStats.value.totalTrades} ไม้ในเครื่อง)"
                        )
                        _snackbarMessage.value = "ทดสอบ Standalone Practice ผ่าน (Balance $${format2(bal)} • SIM Locked)"
                    }
                }
            } finally {
                _isAuthBusy.value = false
            }
        }
    }

    fun signOutPracticeAccount(clearSavedCredentials: Boolean = false) {
        viewModelScope.launch {
            _isAuthBusy.value = true
            try {
                val policy = currentRiskPolicy()
                if (policy.autoTradeEnabled) {
                    localRepository.saveRiskPolicy(policy.copy(autoTradeEnabled = false))
                }
                backendClient.disconnectTickStream()
                iqOptionClient.disconnect()
                pendingIqTrades.clear()

                val baseUrl = integrationSettings.value.backendBaseUrl
                if (practiceSession.value.connectionMode == PracticeConnectionMode.HYBRID_BACKEND &&
                    backendClient.isValidHttpUrl(baseUrl)
                ) {
                    backendClient.logoutPracticeAccount(baseUrl, credentialVault.getBackendToken())
                }

                credentialVault.clearPracticeSession(clearSavedCredentials)
                val prev = practiceSession.value
                _livePracticeSession.value = PracticeSessionState(
                    isAuthenticated = false,
                    email = if (clearSavedCredentials) "" else prev.email,
                    emailMasked = if (clearSavedCredentials) "" else prev.emailMasked,
                    displayName = prev.displayName,
                    accountType = "PRACTICE",
                    connectionMode = prev.connectionMode,
                    connected = false,
                    connectorName = prev.connectorName,
                    practiceBalance = prev.practiceBalance,
                    rememberSession = if (clearSavedCredentials) false else prev.rememberSession,
                    statusDetail = "ออกจากระบบบัญชี Practice แล้ว",
                    sessionId = "",
                    hasSavedCredentials = !clearSavedCredentials && prev.hasSavedCredentials
                )
                _authError.value = null
                _snackbarMessage.value = if (clearSavedCredentials) {
                    "ออกจากระบบและล้างข้อมูลรหัสผ่านที่เข้ารหัสแล้ว"
                } else {
                    "ออกจากระบบบัญชี Practice แล้ว"
                }
            } finally {
                _isAuthBusy.value = false
            }
        }
    }

    fun updateLocalTraderName(displayName: String) {
        viewModelScope.launch {
            localRepository.updateDisplayName(currentUserId, displayName)
                .onSuccess { _snackbarMessage.value = "บันทึกชื่อโปรไฟล์ลง SQLite แล้ว" }
                .onFailure { _snackbarMessage.value = "บันทึกชื่อโปรไฟล์ไม่สำเร็จ: ${it.localizedMessage}" }
        }
    }

    fun saveIntegrationsAndTestBackend(
        backendBaseUrl: String,
        backendWsUrl: String,
        telegramChatId: String,
        notifyOnSignal: Boolean,
        notifyOnTradeResult: Boolean,
        notifyOnRiskStop: Boolean,
        notifyDailySummary: Boolean,
        enableLocalNotifications: Boolean,
        newBackendToken: String?,
        newTelegramBotToken: String?
    ) {
        viewModelScope.launch {
            val willHaveToken = !newBackendToken.isNullOrBlank() ||
                !credentialVault.getBackendToken().isNullOrBlank()
            if (backendBaseUrl.isNotBlank() && !backendClient.isSafeTokenTransport(backendBaseUrl, willHaveToken)) {
                _snackbarMessage.value = "คำเตือนความปลอดภัย: ต้องใช้ https:// เมื่อส่ง Bearer Token ไปยังโฮสต์ภายนอก"
                return@launch
            }
            if (backendWsUrl.isNotBlank() && !backendClient.isSafeTokenTransport(backendWsUrl, willHaveToken)) {
                _snackbarMessage.value = "คำเตือนความปลอดภัย: ต้องใช้ wss:// เมื่อส่ง Bearer Token ไปยัง WebSocket ภายนอก"
                return@launch
            }
            credentialVault.saveIntegrationSettings(
                backendBaseUrl = backendBaseUrl,
                backendWsUrl = backendWsUrl,
                telegramChatId = telegramChatId,
                notifyOnSignal = notifyOnSignal,
                notifyOnTradeResult = notifyOnTradeResult,
                notifyOnRiskStop = notifyOnRiskStop,
                notifyDailySummary = notifyDailySummary,
                newBackendToken = newBackendToken,
                newTelegramBotToken = newTelegramBotToken,
                enableLocalNotifications = enableLocalNotifications
            )
            _snackbarMessage.value = "เข้ารหัส Keystore AES-256-GCM และบันทึกการตั้งค่าแล้ว"
            testBackendConnection()
            startMarketStream()
        }
    }

    fun testBackendConnection() {
        viewModelScope.launch {
            _backendHealth.update { it.copy(checking = true) }
            val url = integrationSettings.value.backendBaseUrl
            val token = credentialVault.getBackendToken()
            val health = backendClient.checkHealth(url, token)
            _backendHealth.value = health
            _snackbarMessage.value = health.statusMessage
            if (health.connected) {
                refreshMlModelsInternal(url, token, _terminalState.value.selectedInstrument)
                refreshBackendExecutionState(url, token)
            }
        }
    }

    fun sendTelegramTest() {
        viewModelScope.launch {
            val token = credentialVault.getTelegramBotToken()
            val chatId = integrationSettings.value.telegramChatId
            val summary = todaySummary()
            val result = telegramNotifier.sendAlert(
                botToken = token,
                chatId = chatId,
                title = "IQ TRADING AI • CONNECTION TEST",
                bodyLines = listOf(
                    "สถานะ Telegram Bot: ปกติ",
                    "โหมดปัจจุบัน: ${currentExecutionMode().name}",
                    "P&L วันนี้: $${format2(summary?.netPnl ?: 0.0)} (${summary?.totalTrades ?: 0} ไม้)"
                )
            )
            _snackbarMessage.value = result.getOrElse { it.localizedMessage ?: "ส่งข้อความทดสอบไม่สำเร็จ" }
        }
    }

    fun sendLocalNotificationTest() {
        val posted = notificationHelper.notifyTest()
        _snackbarMessage.value = if (posted) {
            "ส่งการแจ้งเตือน Local Notification ทดสอบแล้ว"
        } else {
            "กรุณาอนุญาตสิทธิ์ Notification บนอุปกรณ์ก่อนทดสอบ"
        }
    }

    private fun dispatchAlerts(
        isSignal: Boolean = false,
        isTradeResult: Boolean = false,
        isRiskAlert: Boolean = false,
        title: String,
        lines: List<String>
    ) {
        val cfg = integrationSettings.value
        val shouldSend = (isSignal && cfg.notifyOnSignal) ||
            (isTradeResult && cfg.notifyOnTradeResult) ||
            (isRiskAlert && cfg.notifyOnRiskStop)
        if (!shouldSend) return

        if (cfg.enableLocalNotifications) {
            val body = lines.joinToString(" • ")
            when {
                isRiskAlert -> notificationHelper.notifyRiskAlert(title, body)
                isTradeResult -> notificationHelper.notifyTradeResult(title, body)
                isSignal -> notificationHelper.notifySignal(title, body)
            }
        }

        val token = credentialVault.getTelegramBotToken()
        if (!token.isNullOrBlank() && cfg.telegramChatId.isNotBlank()) {
            viewModelScope.launch {
                telegramNotifier.sendAlert(token, cfg.telegramChatId, title, lines)
            }
        }
    }

    private suspend fun updateProfileAndDailySummary(
        pnl: Double,
        won: Boolean,
        isDraw: Boolean = false,
        overrideBalance: Double? = null
    ) {
        val updatedBal = (overrideBalance ?: (currentBalance() + pnl)).coerceAtLeast(0.0)
        localRepository.updateUserBalanceAndMode(
            userId = currentUserId,
            newBalance = updatedBal,
            mode = currentExecutionMode(),
            markSavedTimestamp = true
        )

        val dateKey = localRepository.todayDateKey()
        val existing = todaySummary()
        val newNetPnl = (existing?.netPnl ?: 0.0) + pnl
        val currentDrawdown = if (newNetPnl < 0) -newNetPnl else 0.0
        val summary = DailyPnLSummary(
            id = dateKey,
            userId = currentUserId,
            dateKey = dateKey,
            totalTrades = (existing?.totalTrades ?: 0) + 1,
            wins = (existing?.wins ?: 0) + if (won && !isDraw) 1 else 0,
            losses = (existing?.losses ?: 0) + if (!won && !isDraw) 1 else 0,
            netPnl = newNetPnl,
            consecutiveLosses = when {
                won -> 0
                isDraw -> existing?.consecutiveLosses ?: 0
                else -> (existing?.consecutiveLosses ?: 0) + 1
            },
            peakDrawdown = maxOf(existing?.peakDrawdown ?: 0.0, currentDrawdown)
        )
        localRepository.upsertDailySummary(summary)
    }

    private fun finishPipeline(stage: ExecutionStage, message: String) {
        val normalized = message.lowercase()
        val level = when {
            listOf("ไม่สำเร็จ", "ปฏิเสธ", "ผิดพลาด", "ระงับ", "ไม่พอ", "ไม่พร้อม", "error", "failed", "rejected").any(normalized::contains) ->
                TerminalLogLevel.ERROR
            listOf("unknown", "pending", "รอผล", "reconcile").any(normalized::contains) ->
                TerminalLogLevel.WARNING
            else -> TerminalLogLevel.INFO
        }
        appendTerminalLog(level, "EXECUTION", "${stage.name}: $message")
        _terminalState.update {
            it.copy(executionStage = stage, isOrderInFlight = false, lastOrderFeedback = message)
        }
        _snackbarMessage.value = message
    }

    fun setTerminalLogLevel(level: TerminalLogLevel) {
        _terminalState.update { it.copy(terminalLogLevel = level) }
    }

    fun clearTerminalLogs() {
        _terminalState.update { it.copy(terminalLogs = emptyList()) }
    }

    private fun appendTerminalLog(level: TerminalLogLevel, source: String, message: String) {
        val safeMessage = SecretRedactor.redact(message).take(500)
        val entry = TerminalLogEntry(
            id = System.nanoTime(),
            timestampMillis = System.currentTimeMillis(),
            level = level,
            source = source.take(24),
            message = safeMessage
        )
        _terminalState.update { state ->
            state.copy(terminalLogs = (state.terminalLogs + entry).takeLast(300))
        }
        when (level) {
            TerminalLogLevel.DEBUG -> Log.d(TAG, "[$source] $safeMessage")
            TerminalLogLevel.INFO -> Log.i(TAG, "[$source] $safeMessage")
            TerminalLogLevel.WARNING -> Log.w(TAG, "[$source] $safeMessage")
            TerminalLogLevel.ERROR -> Log.e(TAG, "[$source] $safeMessage")
        }
    }

    private fun activeStrategy(): StrategyConfig {
        val list = (strategiesState.value as? LocalUiState.Success)?.data.orEmpty()
        return list.firstOrNull { it.active } ?: list.firstOrNull() ?: StrategyConfig(userId = currentUserId)
    }

    private fun effectiveActiveStrategy(): StrategyConfig {
        val base = activeStrategy()
        val term = _terminalState.value
        return base.copy(
            instrument = term.selectedInstrument,
            timeframe = term.selectedTimeframe.code,
            expirySeconds = IqOptionProtocolCodec.BINARY_CONTRACT_EXPIRY_SECONDS
        )
    }

    private fun currentRiskPolicy(): RiskPolicy =
        (riskPolicyState.value as? LocalUiState.Success)?.data ?: RiskPolicy(userId = currentUserId)

    private fun currentTrades(): List<TradeRecord> =
        (tradesState.value as? LocalUiState.Success)?.data.orEmpty()

    private fun todaySummary(): DailyPnLSummary? {
        val key = localRepository.todayDateKey()
        return (dailySummariesState.value as? LocalUiState.Success)?.data.orEmpty().firstOrNull { it.dateKey == key }
    }

    private fun currentBalance(): Double =
        (profileState.value as? LocalUiState.Success)?.data?.simulationBalance ?: 10000.0

    private fun currentExecutionMode(): ExecutionMode =
        ExecutionMode.safeValueOf((profileState.value as? LocalUiState.Success)?.data?.executionMode)

    private fun unwrapSqlError(error: Throwable, fallback: String): String {
        if (error is CancellationException) throw error
        Log.w(TAG, "Local SQLite stream error", error)
        return error.localizedMessage ?: fallback
    }

    private fun format2(value: Double): String = String.format("%.2f", value)
    private fun formatPrice(value: Double): String =
        if (value >= 100.0) String.format("%.2f", value) else String.format("%.5f", value)

    override fun onCleared() {
        super.onCleared()
        marketFeedJob?.cancel()
        backendClient.disconnectTickStream()
        iqOptionClient.disconnect()
    }

    private companion object {
        const val TAG = "TradingViewModel"
    }
}
