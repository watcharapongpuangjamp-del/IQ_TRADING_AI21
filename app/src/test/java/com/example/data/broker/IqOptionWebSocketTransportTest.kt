package com.example.data.broker

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IqOptionWebSocketTransportTest {

    @Test
    fun acceptsOnlyFixedIqOptionSecureEndpoint() {
        assertTrue(
            IqOptionWebSocketTransport.isAllowedEndpoint(
                "wss://iqoption.com/echo/websocket"
            )
        )
    }

    @Test
    fun rejectsNonTlsEndpoint() {
        assertFalse(
            IqOptionWebSocketTransport.isAllowedEndpoint(
                "ws://iqoption.com/echo/websocket"
            )
        )
    }

    @Test
    fun rejectsDifferentHost() {
        assertFalse(
            IqOptionWebSocketTransport.isAllowedEndpoint(
                "wss://attacker.example/echo/websocket"
            )
        )
    }

    @Test
    fun rejectsDifferentPathOrQuery() {
        assertFalse(
            IqOptionWebSocketTransport.isAllowedEndpoint(
                "wss://iqoption.com/other"
            )
        )
        assertFalse(
            IqOptionWebSocketTransport.isAllowedEndpoint(
                "wss://iqoption.com/echo/websocket?redirect=attacker"
            )
        )
    }
    @Test
    fun rejectsUnexpectedPortCredentialsAndFragments() {
        assertFalse(
            IqOptionWebSocketTransport.isAllowedEndpoint(
                "wss://iqoption.com:9443/echo/websocket"
            )
        )
        assertFalse(
            IqOptionWebSocketTransport.isAllowedEndpoint(
                "wss://user:pass@iqoption.com/echo/websocket"
            )
        )
        assertFalse(
            IqOptionWebSocketTransport.isAllowedEndpoint(
                "wss://iqoption.com/echo/websocket#fragment"
            )
        )
    }

}
