package com.example.data.broker

import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl

/**
 * Process-memory-only cookie jar for the IQ Option authentication flow.
 *
 * It intentionally does not write cookies to Room, DataStore, files or logs.
 * Create a new instance for each login session and clear it on disconnect.
 */
class InMemoryBrokerCookieJar : CookieJar {
    private val lock = Any()
    private val cookiesByHost = mutableMapOf<String, List<Cookie>>()

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        synchronized(lock) {
            val current = cookiesByHost[url.host].orEmpty()
                .filterNot { existing -> cookies.any { it.name == existing.name && it.matches(url) } }
            cookiesByHost[url.host] = current + cookies
        }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> =
        synchronized(lock) {
            cookiesByHost[url.host].orEmpty().filter { it.matches(url) && it.expiresAt > System.currentTimeMillis() }
        }

    fun findCookie(name: String): String? = synchronized(lock) {
        cookiesByHost.values.flatten().firstOrNull { it.name == name && it.expiresAt > System.currentTimeMillis() }?.value
    }

    fun clear() {
        synchronized(lock) {
            cookiesByHost.clear()
        }
    }

    fun cookieNames(): Set<String> = synchronized(lock) {
        cookiesByHost.values.flatten().map { it.name }.toSet()
    }
}
