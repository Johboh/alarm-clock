package dev.johboh.alarmclock.system

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalNetworkTest {
    @Test
    fun localAddresses() {
        for (url in listOf(
            "http://192.168.1.10:8123/api",
            "http://10.0.2.2:8099/hook",
            "https://172.20.0.5/x",
            "http://169.254.1.1/",
            "http://homeassistant.local:8123/",
            "http://nas/",
            "http://[fd00::1]/",
            "http://100.100.1.2/",
        )) {
            assertTrue(url, LocalNetwork.isLocal(url))
        }
    }

    @Test
    fun publicAddresses() {
        for (url in listOf(
            "https://example.com/hook",
            "https://8.8.8.8/",
            "https://172.32.0.1/",
            "http://[2001:db8::1]/",
            "not a url",
        )) {
            assertFalse(url, LocalNetwork.isLocal(url))
        }
    }
}
