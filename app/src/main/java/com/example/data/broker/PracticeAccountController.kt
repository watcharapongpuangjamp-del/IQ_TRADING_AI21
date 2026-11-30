package com.example.data.broker

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

sealed interface PracticeAccountState {
    data object Disconnected : PracticeAccountState
    data object Connecting : PracticeAccountState
    data class Connected(val session: BrokerSession) : PracticeAccountState
    data class ChallengeRequired(val challengeType: String, val message: String) : PracticeAccountState
    data class Failed(val reasonCode: String, val message: String) : PracticeAccountState
}

/**
 * Coordinates a PRACTICE-only session. It does not persist credentials itself.
 * The UI must explicitly opt in before the caller stores credentials in Android Keystore.
 */
class PracticeAccountController(
    private val gateway: PracticeBrokerGateway,
    private val persistCredentials: (email: String, password: String) -> Unit = { _, _ -> },
    private val clearPersistedCredentials: () -> Unit = {}
) {
    private val mutex = Mutex()
    @Volatile
    var state: PracticeAccountState = PracticeAccountState.Disconnected
        private set

    suspend fun connect(
        email: String,
        password: CharArray,
        rememberCredentials: Boolean,
        nowMillis: () -> Long = System::currentTimeMillis
    ): PracticeAccountState = mutex.withLock {
        if (email.isBlank() || password.isEmpty()) {
            password.fill('\u0000')
            state = PracticeAccountState.Failed(
                "INVALID_CREDENTIALS",
                "Email and password are required."
            )
            return@withLock state
        }

        state = PracticeAccountState.Connecting
        try {
            when (val result = gateway.connect(email.trim(), password)) {
                is BrokerConnectionResult.Connected -> {
                    val verified = gateway.getSession()
                    if (verified == null ||
                        verified != result.session ||
                        !PracticeSessionGate.validate(verified, nowMillis())
                    ) {
                        gateway.disconnect()
                        state = PracticeAccountState.Failed(
                            "SESSION_VERIFICATION_FAILED",
                            "Broker session, account mode, or account details could not be verified."
                        )
                    } else {
                        if (rememberCredentials) {
                            persistCredentials(email.trim(), String(password))
                        } else {
                            clearPersistedCredentials()
                        }
                        state = PracticeAccountState.Connected(verified)
                    }
                }
                is BrokerConnectionResult.ChallengeRequired -> {
                    gateway.disconnect()
                    state = PracticeAccountState.ChallengeRequired(
                        result.challengeType,
                        result.message
                    )
                }
                is BrokerConnectionResult.Failed -> {
                    gateway.disconnect()
                    state = PracticeAccountState.Failed(result.reasonCode, result.message)
                }
            }
        } catch (error: Exception) {
            runCatching { gateway.disconnect() }
            state = PracticeAccountState.Failed(
                "CONNECTION_ERROR",
                error.message?.take(240) ?: "Connection failed."
            )
        } finally {
            password.fill('\u0000')
        }
        state
    }

    suspend fun disconnect() = mutex.withLock {
        runCatching { gateway.disconnect() }
        state = PracticeAccountState.Disconnected
    }

    fun clearRememberedCredentials() {
        clearPersistedCredentials()
    }
}
