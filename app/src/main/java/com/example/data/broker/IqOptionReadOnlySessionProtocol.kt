package com.example.data.broker

import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject

/**
 * Read-only protocol handshake based on the message dispatch behavior in
 * iqair-1.0.0/iqair/ws/client.py and request builders in iqair-1.0.0/iqair/api.py.
 *
 * A successful result means only that the SSID was accepted, timeSync was observed,
 * and the profile advertised a PRACTICE (type 4) balance. It does not yet mean that
 * a balance amount/currency or market-data stream has been verified.
 */
class IqOptionReadOnlySessionProtocol(
    private val transport: IqOptionWebSocketTransport,
    private val timeoutMillis: Long = DEFAULT_RESPONSE_TIMEOUT_MILLIS
) {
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
    suspend fun authenticateSession(ssid: String): ProfileSnapshot = withTimeout(timeoutMillis) {
        require(ssid.isNotBlank()) { "Session identifier is missing." }
        check(transport.state == IqOptionWebSocketTransport.State.OPEN) {
            "WebSocket must be open before SSID authentication."
        }

        transport.send("ssid", ssid)
        var timeSyncSeen = false
        var profile: ProfileSnapshot? = null

        while (!timeSyncSeen || profile == null) {
            val frame = JSONObject(transport.receive())
            when (frame.optString("name")) {
                "timeSync" -> {
                    val timestamp = frame.opt("msg")
                    require(timestamp != null && timestamp.toString().isNotBlank() && timestamp.toString() != "0") {
                        "Invalid timeSync event."
                    }
                    timeSyncSeen = true
                }
                "profile" -> {
                    profile = parseProfileMessage(frame)
                }
                "connection-state" -> {
                    val state = frame.optJSONObject("msg")?.optString("state").orEmpty()
                    if (state == "auth_failed" || state == "disconnected") {
                        throw IllegalStateException("Broker rejected or closed the authenticated session.")
                    }
                }
            }
        }
        val verifiedProfile = profile ?: throw IllegalStateException("Authenticated profile was not received.")
        verifiedProfile.requireSinglePracticeBalance()
        verifiedProfile
    }

    /**
     * Sends the exact get-balances request used by iqair 1.0.0 and waits for a
     * balances event. The caller must compare the returned balanceId with the
     * verified type-4 profile balance before displaying amount/currency.
     */
    suspend fun requestBalances(): List<BalanceSnapshot> = withTimeout(timeoutMillis) {
        check(transport.state == IqOptionWebSocketTransport.State.OPEN) {
            "Authenticated WebSocket transport is not open."
        }
        transport.send(
            "sendMessage",
            JSONObject()
                .put("name", "get-balances")
                .put("version", "1.0")
        )

        while (true) {
            val frame = JSONObject(transport.receive())
            if (frame.optString("name") == "balances") {
                return@withTimeout parseBalancesMessage(frame)
            }
        }
        @Suppress("UNREACHABLE_CODE")
        emptyList()
    }

    companion object {
        const val DEFAULT_RESPONSE_TIMEOUT_MILLIS = 12_000L
        const val PRACTICE_BALANCE_TYPE = 4

        internal fun parseProfileMessage(frame: JSONObject): ProfileSnapshot {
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
                require(currency.matches(Regex("[A-Z]{3}"))) {
                    "Balance response currency is invalid."
                }
                BalanceSnapshot(id, amount, currency)
            }
    }
}
