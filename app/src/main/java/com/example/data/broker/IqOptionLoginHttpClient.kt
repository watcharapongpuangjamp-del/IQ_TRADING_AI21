package com.example.data.broker

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

sealed interface IqOptionLoginResult {
    data class Authenticated(val sessionCookiePresent: Boolean) : IqOptionLoginResult
    data class ChallengeRequired(val challengeHint: String) : IqOptionLoginResult
    data class Rejected(val httpStatus: Int, val reasonCode: String) : IqOptionLoginResult
    data object SessionCookieMissing : IqOptionLoginResult
    data object NetworkFailure : IqOptionLoginResult
}

/**
 * Minimal HTTPS login exchange derived from iqair-1.0.0/iqair/http/login.py.
 *
 * Endpoint and form fields mirror the supplied source:
 * POST https://auth.iqoption.com/api/v2/login
 * identifier=<username>&password=<password>
 *
 * This class does not establish the WebSocket, authenticate the SSID, select PRACTICE,
 * or assert that the account is connected. A successful HTTP response is only the
 * first stage of authentication. The caller must continue with the WebSocket SSID
 * acknowledgement and authenticated profile read-back.
 */
class IqOptionLoginHttpClient(
    val cookieJar: InMemoryBrokerCookieJar = InMemoryBrokerCookieJar(),
    private val client: OkHttpClient = OkHttpClient.Builder()
        .cookieJar(cookieJar)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build(),
    private val endpoint: String = LOGIN_ENDPOINT
) {
    init {
        require(endpoint.startsWith("https://")) {
            "Only HTTPS login endpoints are allowed."
        }
    }

    suspend fun login(identifier: String, password: CharArray): IqOptionLoginResult =
        withContext(Dispatchers.IO) {
            if (identifier.isBlank() || password.isEmpty()) {
                password.fill('\u0000')
                return@withContext IqOptionLoginResult.Rejected(0, "INVALID_CREDENTIALS")
            }

            try {
                // OkHttp FormBody accepts String values. This temporary String cannot be
                // reliably zeroed by the JVM; the caller's mutable CharArray is wiped below.
                val passwordValue = String(password)
                val body = FormBody.Builder()
                    .add("identifier", identifier.trim())
                    .add("password", passwordValue)
                    .build()

                val request = Request.Builder()
                    .url(endpoint)
                    .post(body)
                    .header("Accept", "application/json")
                    .build()

                client.newCall(request).execute().use { response ->
                    val responseText = response.body?.string().orEmpty()
                    val ssid = cookieJar.findCookie("ssid")
                    if (response.code in 200..299 && !ssid.isNullOrBlank()) {
                        IqOptionLoginResult.Authenticated(sessionCookiePresent = true)
                    } else if (looksLikeChallenge(responseText)) {
                        IqOptionLoginResult.ChallengeRequired("Additional verification is required.")
                    } else if (response.code in 200..299) {
                        IqOptionLoginResult.SessionCookieMissing
                    } else {
                        IqOptionLoginResult.Rejected(
                            httpStatus = response.code,
                            reasonCode = "HTTP_AUTH_REJECTED"
                        )
                    }
                }
            } catch (_: IOException) {
                IqOptionLoginResult.NetworkFailure
            } catch (_: Exception) {
                IqOptionLoginResult.NetworkFailure
            } finally {
                password.fill('\u0000')
            }
        }

    fun sessionId(): String? = cookieJar.findCookie("ssid")

    fun clearSession() {
        cookieJar.clear()
    }

    private fun looksLikeChallenge(body: String): Boolean {
        val normalized = body.lowercase()
        return listOf(
            "two_factor",
            "two-factor",
            "two factor",
            "otp",
            "verification_required",
            "verification required",
            "challenge"
        ).any(normalized::contains)
    }

    companion object {
        const val LOGIN_ENDPOINT = "https://auth.iqoption.com/api/v2/login"
    }
}
