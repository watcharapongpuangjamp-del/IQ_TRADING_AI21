package com.example.data.broker

import org.json.JSONArray
import org.json.JSONObject

data class BrokerProfileBalance(
    val id: String,
    val type: Int,
    val currency: String?,
    val amount: Double?
)

data class BrokerProfileSnapshot(
    val userId: String?,
    val selectedBalanceId: String?,
    val balances: List<BrokerProfileBalance>
)

sealed interface PracticeProfileCheck {
    data class Verified(val practiceBalanceId: String, val balance: BrokerProfileBalance) : PracticeProfileCheck
    data object ProfileMissing : PracticeProfileCheck
    data object NoPracticeBalance : PracticeProfileCheck
    data object SelectedBalanceMismatch : PracticeProfileCheck
    data object InvalidProfile : PracticeProfileCheck
}

/**
 * Strict parser for the profile shape consumed by iqair 1.0.0.
 *
 * The source reads profile message "msg", optionally unwraps msg.result,
 * then reads balances[].id and balances[].type. It maps type 4 to PRACTICE
 * and type 1 to REAL. This parser deliberately never returns a REAL balance.
 */
object IqOptionPracticeProfileParser {

    fun parseProfileMessage(rawFrame: String): BrokerProfileSnapshot? {
        return try {
            val envelope = JSONObject(rawFrame)
            if (envelope.optString("name") != "profile") return null
            var payload = envelope.opt("msg") as? JSONObject ?: return null
            val nestedResult = payload.opt("result")
            if (nestedResult is JSONObject) payload = nestedResult

            val balancesJson = payload.optJSONArray("balances") ?: return null
            val balances = parseBalances(balancesJson) ?: return null
            if (balances.isEmpty()) return null

            BrokerProfileSnapshot(
                userId = payload.optionalString("user_id"),
                selectedBalanceId = payload.optionalString("balance_id"),
                balances = balances
            )
        } catch (_: Exception) {
            null
        }
    }

    fun findPracticeBalance(profile: BrokerProfileSnapshot): BrokerProfileBalance? =
        profile.balances.singleOrNull { it.type == PRACTICE_BALANCE_TYPE }

    /**
     * Call after the app has requested selection of the PRACTICE balance and then
     * received a fresh profile/read-back. Do not pass the locally requested ID as
     * proof; selectedBalanceId must come from the broker profile payload.
     */
    fun verifySelectedPracticeBalance(
        profile: BrokerProfileSnapshot?,
        expectedPracticeBalanceId: String
    ): PracticeProfileCheck {
        if (profile == null) return PracticeProfileCheck.ProfileMissing
        if (expectedPracticeBalanceId.isBlank()) return PracticeProfileCheck.InvalidProfile

        val practiceBalances = profile.balances.filter { it.type == PRACTICE_BALANCE_TYPE }
        if (practiceBalances.isEmpty()) return PracticeProfileCheck.NoPracticeBalance
        if (practiceBalances.size != 1) return PracticeProfileCheck.InvalidProfile

        val practice = practiceBalances.single()
        if (practice.id != expectedPracticeBalanceId ||
            profile.selectedBalanceId != expectedPracticeBalanceId
        ) {
            return PracticeProfileCheck.SelectedBalanceMismatch
        }
        return PracticeProfileCheck.Verified(expectedPracticeBalanceId, practice)
    }

    private fun parseBalances(array: JSONArray): List<BrokerProfileBalance>? {
        val result = ArrayList<BrokerProfileBalance>(array.length())
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: return null
            val id = item.optionalString("id") ?: return null
            val type = item.optInt("type", Int.MIN_VALUE)
            if (type == Int.MIN_VALUE) return null
            val amount = if (item.has("amount") && !item.isNull("amount")) {
                item.optDouble("amount", Double.NaN).takeIf { it.isFinite() }
            } else null
            result += BrokerProfileBalance(
                id = id,
                type = type,
                currency = item.optionalString("currency"),
                amount = amount
            )
        }
        return result
    }

    private fun JSONObject.optionalString(key: String): String? {
        if (!has(key) || isNull(key)) return null
        val value = opt(key) ?: return null
        return when (value) {
            is String -> value.takeIf { it.isNotBlank() }
            is Number -> value.toString()
            else -> null
        }
    }

    const val PRACTICE_BALANCE_TYPE = 4
    const val REAL_BALANCE_TYPE = 1
}
