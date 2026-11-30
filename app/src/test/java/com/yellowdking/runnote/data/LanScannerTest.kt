package com.yellowdking.runnote.data

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket

class LanScannerTest {

    @Test
    fun buildSubnetInfoParsesPrefixAndFallbackGateway() {
        val info = LanScanner.buildSubnetInfo("192.168.10.42", prefixLen = 24)
        assertNotNull(info)
        assertEquals("192.168.10.42", info!!.localIp)
        assertEquals("192.168.10.1", info.gatewayIp)
        assertEquals("192.168.10.0/24", info.cidr)
        assertEquals("192.168.10", info.prefixIp)

        val withCustomGw = LanScanner.buildSubnetInfo("10.0.5.20", prefixLen = 16, gatewayIp = "10.0.5.254")
        assertNotNull(withCustomGw)
        assertEquals("10.0.5.254", withCustomGw!!.gatewayIp)
        assertEquals("10.0.5.0/24", withCustomGw.cidr)

        assertNull(LanScanner.buildSubnetInfo("not-an-ip"))
        assertNull(LanScanner.buildSubnetInfo("999.1.2.3"))
    }

    @Test
    fun inferDeviceTypeClassifiesGatewaySelfAndPortSignatures() {
        assertEquals("router", LanScanner.inferDeviceType("192.168.1.1", listOf(80, 53), isGateway = true, isSelf = false).first)
        assertEquals("phone", LanScanner.inferDeviceType("192.168.1.50", emptyList(), isGateway = false, isSelf = true).first)
        assertEquals("nas", LanScanner.inferDeviceType("192.168.1.10", listOf(5000, 445), isGateway = false, isSelf = false).first)
        assertEquals("nas", LanScanner.inferDeviceType("192.168.1.11", listOf(5001), isGateway = false, isSelf = false).first)
        assertEquals("server", LanScanner.inferDeviceType("192.168.1.20", listOf(22, 443), isGateway = false, isSelf = false).first)
        assertEquals("pc", LanScanner.inferDeviceType("192.168.1.30", listOf(3389), isGateway = false, isSelf = false).first)
        assertEquals("pc", LanScanner.inferDeviceType("192.168.1.31", listOf(445), isGateway = false, isSelf = false).first)
        assertEquals("iot", LanScanner.inferDeviceType("192.168.1.40", listOf(554), isGateway = false, isSelf = false).first)
        assertEquals("ap", LanScanner.inferDeviceType("192.168.1.2", listOf(80), isGateway = false, isSelf = false).first)
        assertEquals("iot", LanScanner.inferDeviceType("192.168.1.99", emptyList(), isGateway = false, isSelf = false).first)
    }

    @Test
    fun probeDevicesDetectsLoopbackOnlineAndInvalidOffline() = runTest {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use {
            val res = LanScanner.probeDevices(listOf("127.0.0.1", "invalid-ip", ""))
            assertEquals(2, res.size)
            val loopback = res["127.0.0.1"]
            assertNotNull(loopback)
            assertTrue(loopback!!.online)
            assertTrue(loopback.latencyMs >= 1)

            val invalid = res["invalid-ip"]
            assertNotNull(invalid)
            assertFalse(invalid!!.online)
            assertEquals(0, invalid.latencyMs)
        }
    }
}
