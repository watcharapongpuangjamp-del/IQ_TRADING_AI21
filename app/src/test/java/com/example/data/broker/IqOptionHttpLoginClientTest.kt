package com.example.data.broker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IqOptionHttpLoginClientTest {

    @Test
    fun acceptsSecureSsidCookieScopedToIqOptionDomain() {
        val ssid = IqOptionHttpLoginClient.extractSecureSsid(
            listOf("ssid=practice-session-token; Domain=.iqoption.com; Path=/; Secure; HttpOnly")
        )
        assertEquals("practice-session-token", ssid)
    }

    @Test
    fun rejectsSsidCookieWithoutSecureAttribute() {
        val ssid = IqOptionHttpLoginClient.extractSecureSsid(
            listOf("ssid=insecure-token; Domain=.iqoption.com; Path=/; HttpOnly")
        )
        assertNull(ssid)
    }

    @Test
    fun rejectsSsidCookieScopedToUnrelatedDomain() {
        val ssid = IqOptionHttpLoginClient.extractSecureSsid(
            listOf("ssid=foreign-token; Domain=attacker.example; Path=/; Secure; HttpOnly")
        )
        assertNull(ssid)
    }

    @Test
    fun ignoresOtherCookieNames() {
        val ssid = IqOptionHttpLoginClient.extractSecureSsid(
            listOf("session=not-ssid; Domain=.iqoption.com; Path=/; Secure; HttpOnly")
        )
        assertNull(ssid)
    }
}
