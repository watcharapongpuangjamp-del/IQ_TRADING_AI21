package com.example.data.broker

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject

/**
 * Read-only protocol handshake based on the message dispatch behavior in
 * iqair-1.0.0/iqair/ws/client.py and request builders in iqair-1.0.0/iqair/api.py.
 *
 * The protocol has no verified broker response-correlation contract in this
 * milestone. Therefore this class serializes exchanges and never runs concurrent
 * requests on the same socket. Unknown asynchronous events are ignored, but
 * terminal connection/authentication events fail the exchange closed.
 *
 * A successful result means only that an SSID-associated profile and a valid
 * timeSync event were observed, and the profile advertised one PRACTICE balance.
 * It does not prove order capability or an actively selected trading account.
 */
class IqOptionReadOnlySessionProtocol(
    private val transport: IqOptionWebSocketTransport,
    private val timeoutMillis: Long = DEFAULT_RESPONSE_TIMEOUT_MILLIS
) {
    private val exchangeMutex = Mutex()

    data class ProfileBalance(
        val balanceId: String,
        val type: Int
    )

    data class ProfileSnapshot(
        val userId: String?,
        val balances: List<ProfileBalance>
    ) {
        fun requireSinglePracticeBalance(): ProfileBalance {
            val practice = balances.filter { it.type == PRACTICE_BALANCE_TYPE }
            require(practice.size == 1) {
                "Profile must contain exactly one PRACTICE balance."
            }
            require(practice.single().balanceId.isNotBlank()) {
                "PRACTICE balance ID is missing."
            }
            return practice.single()
        }
    }

    data class BalanceSnapshot(
        val balanceId: String,
        val amount: Double,
        val currencyCode: String
    )

    /**
     * Sends the SSID using the package's "ssid" channel and waits for both the
     * profile push and timeSync. The two events may arrive in either order.
     */
    suspend fun authenticateSession(ssid: String): ProfileSnapshot =
        exchangeMutex.withLock {
            withTimeout(timeoutMillis) {
                require(ssid.isNotBlank()) { "Session identifier is missing." }
                checkTransportOpen("WebSocket must be open before SSID authentication.")

                transport.send("ssid", ssid)
                var timeSyncSeen = false
                var profile: ProfileSnapshot? = null

                while (!timeSyncSeen || profile == null) {
                    checkTransportOpen("WebSocket closed during authentication.")
                    val frame = JSONObject(transport.receive())
                    when (frame.optString("name")) {
                        "timeSync" -> {
                            require(parseTimeSyncTimestamp(frame) != null) {
                                "Invalid timeSync event."
                            }
                            timeSyncSeen = true
                        }
                        "profile" -> {
                            profile = parseProfileMessage(frame)
                        }
                        "connection-state" -> {
                            throwIfTerminalConnectionState(frame)
                        }
                    }
                }

                val verifiedProfile = profile
                    ?: throw IllegalStateException("Authenticated profile was not received.")
                verifiedProfile.requireSinglePracticeBalance()
                verifiedProfile
            }
        }

    /**
     * Sends the exact get-balances request used by iqair 1.0.0 and waits for a
     * balances event. The caller must compare the returned balanceId with the
     * verified type-4 profile balance before displaying amount/currency.
     *
     * The broker response correlation schema has not been proven. This method
     * consequently permits only one outstanding protocol exchange per instance.
     */
    suspend fun requestBalances(): List<BalanceSnapshot> =
        exchangeMutex.withLock {
            withTimeout(timeoutMillis) {
                checkTransportOpen("Authenticated WebSocket transport is not open.")
                transport.send(
                    "sendMessage",
                    JSONObject()
                        .put("name", "get-balances")
                        .put("version", "1.0")
                )

                while (true) {
                    checkTransportOpen("WebSocket closed while waiting for balances.")
                    val frame = JSONObject(transport.receive())
                    when (frame.optString("name")) {
                        "balances" -> return@withTimeout parseBalancesMessage(frame)
                        "connection-state" -> throwIfTerminalConnectionState(frame)
                    }
                }
                @Suppress("UNREACHABLE_CODE")
                emptyList()
            }
        }

    private fun checkTransportOpen(message: String) {
        check(transport.state == IqOptionWebSocketTransport.State.OPEN) { message }
    }

    companion object {
        const val DEFAULT_RESPONSE_TIMEOUT_MILLIS = 12_000L
        const val PRACTICE_BALANCE_TYPE = 4

        /**
         * Returns a positive finite broker timestamp, otherwise null. Do not accept
         * arbitrary non-empty strings such as "unknown" as proof of time synchronization.
         */
        internal fun parseTimeSyncTimestamp(frame: JSONObject): Double? {
            if (frame.optString("name") != "timeSync") return null
            val raw = frame.opt("msg") ?: return null
            if (raw == JSONObject.NULL) return null
            val timestamp = raw.toString().toDoubleOrNull() ?: return null
            return timestamp.takeIf { it.isFinite() && it > 0.0 }
        }

        /** Authentication/transport terminal states invalidate the current session. */
        internal fun isTerminalConnectionState(frame: JSONObject): Boolean {
            if (frame.optString("name") != "connection-state") return false
            val state = frame.optJSONObject("msg")?.optString("state").orEmpty()
            return state.equals("auth_failed", ignoreCase = true) ||
                state.equals("disconnected", ignoreCase = true) ||
                state.equals("closed", ignoreCase = true)
        }

        internal fun throwIfTerminalConnectionState(frame: JSONObject) {
            if (isTerminalConnectionState(frame)) {
                throw IllegalStateException(
                    "Broker rejected authentication or closed the active session."
                )
            }
        }

        internal fun parseProfileMessage(frame: JSONObject): ProfileSnapshot {
            require(frame.optString("name") == "profile") {
                "Unexpected message while parsing broker profile."
            }
            var payload = frame.optJSONObject("msg")
                ?: throw IllegalArgumentException("Profile message payload is missing.")
            payload = payload.optJSONObject("result") ?: payload

            val balancesJson = payload.optJSONArray("balances")
                ?: throw IllegalArgumentException("Profile balance list is missing.")
            val balances = balancesJson.toProfileBalances()
            require(balances.isNotEmpty()) { "Profile contains no account balances." }

            val userId = payload.opt("user_id")
                ?.takeUnless { it == JSONObject.NULL }
                ?.toString()

            return ProfileSnapshot(userId = userId, balances = balances)
        }

        internal fun parseBalancesMessage(frame: JSONObject): List<BalanceSnapshot> {
            require(frame.optString("name") == "balances") {
                "Unexpected message while parsing broker balances."
            }
            val array = frame.optJSONArray("msg")
                ?: throw IllegalArgumentException("Balances response payload is not an array.")
            return array.toBalanceSnapshots()
        }

        private fun JSONArray.toProfileBalances(): List<ProfileBalance> =
            (0 until length()).map { index ->
                val item = optJSONObject(index)
                    ?: throw IllegalArgumentException("Profile balance entry is invalid.")
                val id = item.opt("id")
                    ?.takeUnless { it == JSONObject.NULL }
                    ?.toString()
                    .orEmpty()
                val type = item.optInt("type", Int.MIN_VALUE)
                require(id.isNotBlank() && type != Int.MIN_VALUE) {
                    "Profile balance entry is missing ID or type."
                }
                ProfileBalance(balanceId = id, type = type)
            }

        private fun JSONArray.toBalanceSnapshots(): List<BalanceSnapshot> =
            (0 until length()).map { index ->
                val item = optJSONObject(index)
                    ?: throw IllegalArgumentException("Balance response entry is invalid.")
                val id = item.opt("id")
                    ?.takeUnless { it == JSONObject.NULL }
                    ?.toString()
                    .orEmpty()
                val amount = item.optDouble("amount", Double.NaN)
                val currency = item.optString("currency")
                require(id.isNotBlank() && amount.isFinite() && amount >= 0.0) {
                    "Balance response entry has invalid ID or amount."
                }
                require(currency.matches(Regex("^[A-Z]{3}$"))) {
                    "Balance response currency is invalid."
                }
                BalanceSnapshot(id, amount, currency)
            }
    }
}
