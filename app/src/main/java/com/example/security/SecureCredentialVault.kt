package com.example.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.IntegrationSettings
import com.example.model.PracticeConnectionMode
import com.example.model.PracticeSessionState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val Context.integrationDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "iq_trading_integration_prefs"
)

/**
 * Hardware-backed AES-256-GCM credential vault using AndroidKeyStore.
 * Encrypts Telegram Bot Token, FastAPI Bearer Token, IQ Option SSID, and Practice Account session credentials
 * locally on-device (excluded from Auto-Backup).
 */
class SecureCredentialVault(context: Context) {

    private val appContext = context.applicationContext
    private val encryptedPrefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val volatileFallbackSecrets = mutableMapOf<String, String>()

    private object Keys {
        val BACKEND_BASE_URL = stringPreferencesKey("backend_base_url")
        val BACKEND_WS_URL = stringPreferencesKey("backend_ws_url")
        val TELEGRAM_CHAT_ID = stringPreferencesKey("telegram_chat_id")
        val NOTIFY_SIGNAL = booleanPreferencesKey("notify_signal")
        val NOTIFY_TRADE = booleanPreferencesKey("notify_trade")
        val NOTIFY_RISK = booleanPreferencesKey("notify_risk")
        val NOTIFY_DAILY = booleanPreferencesKey("notify_daily")
        val NOTIFY_LOCAL = booleanPreferencesKey("notify_local")
        val HAS_BACKEND_TOKEN = booleanPreferencesKey("has_backend_token")
        val HAS_TELEGRAM_TOKEN = booleanPreferencesKey("has_telegram_token")

        val PRACTICE_AUTHENTICATED = booleanPreferencesKey("practice_authenticated")
        val PRACTICE_REMEMBER = booleanPreferencesKey("practice_remember")
        val PRACTICE_MODE = stringPreferencesKey("practice_mode")
        val PRACTICE_DISPLAY_NAME = stringPreferencesKey("practice_display_name")
        val PRACTICE_SESSION_ID = stringPreferencesKey("practice_session_id")
        val PRACTICE_CONNECTOR_NAME = stringPreferencesKey("practice_connector_name")
        val PRACTICE_BALANCE = doublePreferencesKey("practice_balance")
        val PRACTICE_BALANCE_ID = longPreferencesKey("practice_balance_id")
        val PRACTICE_CURRENCY = stringPreferencesKey("practice_currency")
        val PRACTICE_STATUS_DETAIL = stringPreferencesKey("practice_status_detail")
        val SELECTED_ML_MODEL_ID = stringPreferencesKey("selected_ml_model_id")
    }

    val settingsFlow: Flow<IntegrationSettings> = appContext.integrationDataStore.data.map { prefs ->
        IntegrationSettings(
            backendBaseUrl = prefs[Keys.BACKEND_BASE_URL].orEmpty(),
            backendWsUrl = prefs[Keys.BACKEND_WS_URL].orEmpty(),
            telegramChatId = prefs[Keys.TELEGRAM_CHAT_ID].orEmpty(),
            notifyOnSignal = prefs[Keys.NOTIFY_SIGNAL] ?: true,
            notifyOnTradeResult = prefs[Keys.NOTIFY_TRADE] ?: true,
            notifyOnRiskStop = prefs[Keys.NOTIFY_RISK] ?: true,
            notifyDailySummary = prefs[Keys.NOTIFY_DAILY] ?: true,
            enableLocalNotifications = prefs[Keys.NOTIFY_LOCAL] ?: true,
            hasBackendToken = prefs[Keys.HAS_BACKEND_TOKEN] ?: !getBackendToken().isNullOrBlank(),
            hasTelegramToken = prefs[Keys.HAS_TELEGRAM_TOKEN] ?: !getTelegramBotToken().isNullOrBlank()
        )
    }

    val practiceSessionFlow: Flow<PracticeSessionState> = appContext.integrationDataStore.data.map { prefs ->
        val savedEmail = getPracticeEmail().orEmpty()
        val hasPassword = !getPracticePassword().isNullOrBlank()
        val remember = prefs[Keys.PRACTICE_REMEMBER] ?: true
        val persistedAuth = prefs[Keys.PRACTICE_AUTHENTICATED] ?: false
        val mode = PracticeConnectionMode.safeValueOf(prefs[Keys.PRACTICE_MODE])
        val balId = prefs[Keys.PRACTICE_BALANCE_ID]?.takeIf { it > 0L }
        PracticeSessionState(
            isAuthenticated = persistedAuth && remember,
            email = savedEmail,
            emailMasked = maskEmail(savedEmail),
            displayName = prefs[Keys.PRACTICE_DISPLAY_NAME].orEmpty().ifBlank { "Practice Trader" },
            accountType = "PRACTICE",
            connectionMode = mode,
            connected = persistedAuth && remember && mode == PracticeConnectionMode.STANDALONE_ON_DEVICE,
            connectorName = prefs[Keys.PRACTICE_CONNECTOR_NAME].orEmpty().ifBlank {
                when (mode) {
                    PracticeConnectionMode.IQ_OPTION_DIRECT -> "IQ Option Practice (Real)"
                    PracticeConnectionMode.HYBRID_BACKEND -> "IQ Option Broker (PRACTICE)"
                    PracticeConnectionMode.STANDALONE_ON_DEVICE -> "Local On-Device Practice"
                }
            },
            practiceBalance = prefs[Keys.PRACTICE_BALANCE] ?: 10000.0,
            practiceBalanceId = balId,
            currency = prefs[Keys.PRACTICE_CURRENCY].orEmpty().ifBlank { "USD" },
            rememberSession = remember,
            statusDetail = prefs[Keys.PRACTICE_STATUS_DETAIL].orEmpty().ifBlank {
                if (persistedAuth && remember) "เชื่อมต่อบัญชี Practice พร้อมทดสอบ"
                else "กรุณาลงชื่อเข้าใช้บัญชี IQ Option Practice เพื่อเริ่มทดสอบการเทรด"
            },
            sessionId = prefs[Keys.PRACTICE_SESSION_ID].orEmpty(),
            hasSavedCredentials = savedEmail.isNotBlank() && hasPassword,
            isRealBrokerSession = persistedAuth && remember && mode != PracticeConnectionMode.STANDALONE_ON_DEVICE
        )
    }

    val selectedMlModelIdFlow: Flow<String> = appContext.integrationDataStore.data.map { prefs ->
        prefs[Keys.SELECTED_ML_MODEL_ID].orEmpty().ifBlank { DEFAULT_LOCAL_MODEL_ID }
    }

    suspend fun saveSelectedMlModelId(modelId: String) {
        val clean = modelId.trim().ifBlank { DEFAULT_LOCAL_MODEL_ID }
        appContext.integrationDataStore.edit { prefs ->
            prefs[Keys.SELECTED_ML_MODEL_ID] = clean
        }
    }

    suspend fun savePracticeSession(
        authenticated: Boolean,
        email: String?,
        password: String?,
        displayName: String,
        connectionMode: PracticeConnectionMode,
        rememberSession: Boolean,
        connectorName: String,
        sessionId: String,
        balance: Double,
        statusDetail: String,
        balanceId: Long? = null,
        currency: String = "USD",
        iqSsid: String? = null
    ) {
        if (email != null) {
            if (email.isBlank()) removeEncryptedSecret(KEY_PRACTICE_EMAIL)
            else storeEncryptedSecret(KEY_PRACTICE_EMAIL, email.trim())
        }
        if (password != null) {
            if (password.isBlank() || !rememberSession) removeEncryptedSecret(KEY_PRACTICE_PASSWORD)
            else storeEncryptedSecret(KEY_PRACTICE_PASSWORD, password)
        } else if (!rememberSession) {
            removeEncryptedSecret(KEY_PRACTICE_PASSWORD)
        }
        if (iqSsid != null) {
            if (iqSsid.isBlank() || !rememberSession) removeEncryptedSecret(KEY_IQ_SSID)
            else storeEncryptedSecret(KEY_IQ_SSID, iqSsid.trim())
        } else if (!rememberSession) {
            removeEncryptedSecret(KEY_IQ_SSID)
        }

        appContext.integrationDataStore.edit { prefs ->
            prefs[Keys.PRACTICE_AUTHENTICATED] = authenticated
            prefs[Keys.PRACTICE_REMEMBER] = rememberSession
            prefs[Keys.PRACTICE_MODE] = connectionMode.name
            prefs[Keys.PRACTICE_DISPLAY_NAME] = displayName.trim().ifBlank { "Practice Trader" }
            prefs[Keys.PRACTICE_CONNECTOR_NAME] = connectorName
            prefs[Keys.PRACTICE_SESSION_ID] = sessionId
            prefs[Keys.PRACTICE_BALANCE] = balance
            if (balanceId != null && balanceId > 0L) {
                prefs[Keys.PRACTICE_BALANCE_ID] = balanceId
            } else {
                prefs.remove(Keys.PRACTICE_BALANCE_ID)
            }
            prefs[Keys.PRACTICE_CURRENCY] = currency.ifBlank { "USD" }
            prefs[Keys.PRACTICE_STATUS_DETAIL] = statusDetail
        }
    }

    suspend fun clearPracticeSession(clearSavedCredentials: Boolean) {
        removeEncryptedSecret(KEY_IQ_SSID)
        if (clearSavedCredentials) {
            removeEncryptedSecret(KEY_PRACTICE_EMAIL)
            removeEncryptedSecret(KEY_PRACTICE_PASSWORD)
        }
        appContext.integrationDataStore.edit { prefs ->
            prefs[Keys.PRACTICE_AUTHENTICATED] = false
            prefs[Keys.PRACTICE_SESSION_ID] = ""
            prefs.remove(Keys.PRACTICE_BALANCE_ID)
            prefs[Keys.PRACTICE_STATUS_DETAIL] = "ออกจากระบบบัญชี Practice แล้ว"
        }
    }

    fun getPracticeEmail(): String? = readEncryptedSecret(KEY_PRACTICE_EMAIL)

    fun getPracticePassword(): String? = readEncryptedSecret(KEY_PRACTICE_PASSWORD)

    fun getIqOptionSsid(): String? = readEncryptedSecret(KEY_IQ_SSID)

    suspend fun saveIntegrationSettings(
        backendBaseUrl: String,
        backendWsUrl: String,
        telegramChatId: String,
        notifyOnSignal: Boolean,
        notifyOnTradeResult: Boolean,
        notifyOnRiskStop: Boolean,
        notifyDailySummary: Boolean,
        newBackendToken: String?,
        newTelegramBotToken: String?,
        enableLocalNotifications: Boolean = true
    ) {
        if (newBackendToken != null) {
            if (newBackendToken.isBlank()) removeEncryptedSecret(KEY_BACKEND_TOKEN)
            else storeEncryptedSecret(KEY_BACKEND_TOKEN, newBackendToken.trim())
        }
        if (newTelegramBotToken != null) {
            if (newTelegramBotToken.isBlank()) removeEncryptedSecret(KEY_TELEGRAM_TOKEN)
            else storeEncryptedSecret(KEY_TELEGRAM_TOKEN, newTelegramBotToken.trim())
        }

        appContext.integrationDataStore.edit { prefs ->
            prefs[Keys.BACKEND_BASE_URL] = backendBaseUrl.trim()
            prefs[Keys.BACKEND_WS_URL] = backendWsUrl.trim()
            prefs[Keys.TELEGRAM_CHAT_ID] = telegramChatId.trim()
            prefs[Keys.NOTIFY_SIGNAL] = notifyOnSignal
            prefs[Keys.NOTIFY_TRADE] = notifyOnTradeResult
            prefs[Keys.NOTIFY_RISK] = notifyOnRiskStop
            prefs[Keys.NOTIFY_DAILY] = notifyDailySummary
            prefs[Keys.NOTIFY_LOCAL] = enableLocalNotifications
            prefs[Keys.HAS_BACKEND_TOKEN] = !getBackendToken().isNullOrBlank()
            prefs[Keys.HAS_TELEGRAM_TOKEN] = !getTelegramBotToken().isNullOrBlank()
        }
    }

    fun getBackendToken(): String? = readEncryptedSecret(KEY_BACKEND_TOKEN)

    fun getTelegramBotToken(): String? = readEncryptedSecret(KEY_TELEGRAM_TOKEN)

    fun verifyKeystoreReady(): Boolean = try {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateAesKey())
        cipher.iv.isNotEmpty()
    } catch (_: Exception) {
        false
    }

    private fun getOrCreateAesKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    private fun storeEncryptedSecret(prefKey: String, plaintext: String) {
        try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateAesKey())
            val iv = cipher.iv
            val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
            val encoded = Base64.encodeToString(iv, Base64.NO_WRAP) + ":" +
                Base64.encodeToString(ciphertext, Base64.NO_WRAP)
            encryptedPrefs.edit().putString(prefKey, encoded).apply()
            volatileFallbackSecrets.remove(prefKey)
        } catch (_: Exception) {
            // In non-device JVM test environments (e.g., Robolectric without AndroidKeyStore),
            // keep secrets strictly in volatile memory rather than writing plaintext to disk.
            volatileFallbackSecrets[prefKey] = plaintext
        }
    }

    private fun readEncryptedSecret(prefKey: String): String? {
        volatileFallbackSecrets[prefKey]?.let { return it }
        val raw = encryptedPrefs.getString(prefKey, null) ?: return null
        val parts = raw.split(":")
        if (parts.size != 2) return null
        return try {
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val ciphertext = Base64.decode(parts[1], Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateAesKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    private fun removeEncryptedSecret(prefKey: String) {
        volatileFallbackSecrets.remove(prefKey)
        encryptedPrefs.edit().remove(prefKey).apply()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "iq_trading_vault_aes_key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val PREFS_NAME = "iq_trading_secure_vault"
        private const val KEY_BACKEND_TOKEN = "enc_backend_token"
        private const val KEY_TELEGRAM_TOKEN = "enc_telegram_bot_token"
        private const val KEY_PRACTICE_EMAIL = "enc_practice_email"
        private const val KEY_PRACTICE_PASSWORD = "enc_practice_password"
        private const val KEY_IQ_SSID = "enc_iq_option_ssid"
        const val DEFAULT_LOCAL_MODEL_ID = "local_xgb_ensemble"

        fun maskEmail(email: String?): String {
            val clean = email?.trim().orEmpty()
            if (clean.isEmpty() || !clean.contains("@")) return "practice@local"
            val parts = clean.split("@", limit = 2)
            val local = parts[0]
            val domain = parts.getOrElse(1) { "local" }
            return if (local.length <= 2) "${local.firstOrNull() ?: '*'}***@$domain"
            else "${local.take(2)}***@$domain"
        }
    }
}
