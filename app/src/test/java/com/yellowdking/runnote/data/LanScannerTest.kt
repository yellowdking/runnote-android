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
    fun isPrivateLanIpv4StrictlyFiltersRfc1918AndRejectsVpnFakeIp() {
        // Allowed RFC1918 ranges
        assertTrue(LanScanner.isPrivateLanIpv4("192.168.1.1"))
        assertTrue(LanScanner.isPrivateLanIpv4("10.0.0.1"))
        assertTrue(LanScanner.isPrivateLanIpv4("172.16.0.1"))
        assertTrue(LanScanner.isPrivateLanIpv4("172.31.255.254"))

        // Rejected: Clash/Mihomo fake-IP, CGNAT/Tailscale, link-local, loopback, public, out-of-range
        assertFalse(LanScanner.isPrivateLanIpv4("198.18.0.1"))
        assertFalse(LanScanner.isPrivateLanIpv4("198.19.255.254"))
        assertFalse(LanScanner.isPrivateLanIpv4("100.64.0.1"))
        assertFalse(LanScanner.isPrivateLanIpv4("169.254.1.1"))
        assertFalse(LanScanner.isPrivateLanIpv4("127.0.0.1"))
        assertFalse(LanScanner.isPrivateLanIpv4("172.15.0.1"))
        assertFalse(LanScanner.isPrivateLanIpv4("172.32.0.1"))
        assertFalse(LanScanner.isPrivateLanIpv4("8.8.8.8"))
        assertFalse(LanScanner.isPrivateLanIpv4("not-an-ip"))
    }

    @Test
    fun computeScanHostIpsRespectsExactCidrMask() {
        val slash30 = LanScanner.computeScanHostIps("192.168.1.1", prefixLen = 30)
        assertEquals(listOf("192.168.1.1", "192.168.1.2"), slash30)

        val slash29 = LanScanner.computeScanHostIps("10.0.0.10", prefixLen = 29)
        assertEquals(6, slash29.size)
        assertEquals("10.0.0.9", slash29.first())
        assertEquals("10.0.0.14", slash29.last())

        val slash24 = LanScanner.computeScanHostIps("192.168.31.42", prefixLen = 24)
        assertEquals(254, slash24.size)
        assertEquals("192.168.31.1", slash24.first())
        assertEquals("192.168.31.254", slash24.last())

        val slash16 = LanScanner.computeScanHostIps("10.0.5.20", prefixLen = 16, gatewayIp = "10.0.0.1")
        assertEquals(255, slash16.size)
        assertTrue("10.0.0.1" in slash16)
    }

    @Test
    fun buildAndParseManualSubnetValidatesPrivateLanRanges() {
        val info = LanScanner.buildSubnetInfo("192.168.10.42", prefixLen = 24)
        assertNotNull(info)
        assertEquals("192.168.10.42", info!!.localIp)
        assertEquals("192.168.10.1", info.gatewayIp)
        assertEquals("192.168.10.0/24", info.cidr)
        assertEquals("192.168.10", info.prefixIp)

        val m1 = LanScanner.parseManualSubnet("192.168.1.0/24")
        assertNotNull(m1)
        assertEquals("192.168.1.0/24", m1!!.cidr)
        assertEquals("192.168.1.1", m1.gatewayIp)
        assertEquals(24, m1.prefixLen)

        val m2 = LanScanner.parseManualSubnet("10.0.0.55")
        assertNotNull(m2)
        assertEquals("10.0.0.0/24", m2!!.cidr)
        assertEquals("10.0.0.1", m2.gatewayIp)

        // Reject VPN fake-IP, public IP, and invalid masks
        assertNull(LanScanner.parseManualSubnet("198.18.0.0/30"))
        assertNull(LanScanner.parseManualSubnet("8.8.8.0/24"))
        assertNull(LanScanner.parseManualSubnet("192.168.1.0/8"))
        assertNull(LanScanner.parseManualSubnet("invalid"))
    }

    @Test
    fun isLikelyProxyHijackDetectsFakeNasFlood() {
        val fakePorts = listOf(22, 80, 443, 445, 5000, 5001)
        val flooded = (2..60).map { i ->
            LanDevice(
                ip = "198.18.0.$i",
                name = "NAS .$i",
                deviceType = "nas",
                role = "网络存储",
                openPorts = fakePorts,
                latencyMs = 2,
            )
        }
        assertTrue(LanScanner.isLikelyProxyHijack(flooded))

        val normalLan = listOf(
            LanDevice("192.168.1.1", "主路由器", "router", "网关路由", listOf(53, 80, 443), 2, isGateway = true),
            LanDevice("192.168.1.10", "NAS .10", "nas", "网络存储", listOf(22, 80, 443, 445, 5000), 3),
            LanDevice("192.168.1.20", "电脑 .20", "pc", "电脑终端", listOf(445), 4),
        )
        assertFalse(LanScanner.isLikelyProxyHijack(normalLan))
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
        assertEquals("phone", LanScanner.inferDeviceType("192.168.1.41", listOf(62078), isGateway = false, isSelf = false).first)
        assertEquals("ap", LanScanner.inferDeviceType("192.168.1.2", listOf(80), isGateway = false, isSelf = false).first)
        assertEquals("iot", LanScanner.inferDeviceType("192.168.1.99", emptyList(), isGateway = false, isSelf = false).first)
    }

    @Test
    fun probeDevicesDetectsOpenPortLatencyAndInvalidOffline() = runTest {
        ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).use { srv ->
            val single = LanScanner.probeSingleIp("127.0.0.1", boundNetwork = null, ports = listOf(srv.localPort))
            assertTrue(single.online)
            assertEquals(listOf(srv.localPort), single.openPorts)
            assertEquals("TCP", single.method)
            assertTrue(single.latencyMs >= 1)

            val batch = LanScanner.probeDevices(listOf("127.0.0.1", "invalid-ip", ""))
            assertEquals(2, batch.size)
            val loopback = batch["127.0.0.1"]
            assertNotNull(loopback)
            assertTrue(loopback!!.online)
            assertTrue(loopback.latencyMs >= 1)

            val invalid = batch["invalid-ip"]
            assertNotNull(invalid)
            assertFalse(invalid!!.online)
            assertEquals(0, invalid.latencyMs)
            assertTrue(invalid.openPorts.isEmpty())

            val customProbe = LanScanner.probeSingleDevice("127.0.0.1", extraPorts = listOf(srv.localPort))
            assertTrue(customProbe.online)
            assertTrue(srv.localPort in customProbe.openPorts)
        }
    }

    @Test
    fun netBiosParserServicesAndSmallPortProxyFlood() {
        // 57-byte header + 1 name ("OFFICE-NAS     " + 0x20 + flags 0x0400) + 6-byte MAC
        val nbBuf = ByteArray(57 + 18 + 6)
        nbBuf[56] = 1
        val nameBytes = "OFFICE-NAS     ".toByteArray(Charsets.US_ASCII)
        System.arraycopy(nameBytes, 0, nbBuf, 57, 15)
        nbBuf[57 + 15] = 0x20
        nbBuf[57 + 16] = 0x04
        nbBuf[57 + 17] = 0x00
        val macOffset = 57 + 18
        byteArrayOf(0xAA.toByte(), 0xBB.toByte(), 0xCC.toByte(), 0x11, 0x22, 0x33)
            .copyInto(nbBuf, destinationOffset = macOffset)

        val parsed = LanScanner.parseNetBiosResponse(nbBuf, nbBuf.size)
        assertNotNull(parsed)
        assertEquals("OFFICE-NAS", parsed!!.first)
        assertEquals("AA:BB:CC:11:22:33", parsed.second)

        val svcs = LanScanner.mapPortsToServices(listOf(22, 443, 8123, 18620))
        assertTrue("SSH" in svcs)
        assertTrue("HTTPS" in svcs)
        assertTrue("HomeAssistant" in svcs)
        assertTrue("RunNote-OCR" in svcs)
        assertEquals("printer", LanScanner.inferDeviceType("192.168.1.50", listOf(9100), false, false).first)

        val twoPortFlood = (2..50).map { i ->
            LanDevice(
                ip = "10.0.0.$i",
                name = "设备 .$i",
                deviceType = "ap",
                role = "网络设备",
                openPorts = listOf(80, 443),
                latencyMs = 1,
            )
        }
        assertTrue(LanScanner.isLikelyProxyHijack(twoPortFlood))
    }

    @Test
    fun expandedDiscoveryPortsMacVendorAndHttpBannerParsing() {
        val discoverySet = LanScanner.DISCOVERY_PORTS.toSet()
        val fpSet = LanScanner.FINGERPRINT_PORTS.toSet()
        assertTrue(listOf(22, 53, 80, 443, 445, 631, 5000, 8006, 8080, 8123, 9100, 62078).all { it in discoverySet })
        assertTrue(discoverySet.intersect(fpSet).isEmpty())
        assertEquals(LanScanner.PROBE_PORTS.toSet(), discoverySet + fpSet)

        assertEquals("Apple", LanScanner.lookupVendorByMac("3C:22:FB:11:22:33"))
        assertEquals("Synology", LanScanner.lookupVendorByMac("00-11-32-aa-bb-cc"))
        assertEquals("Proxmox", LanScanner.lookupVendorByMac("bc:24:11:01:02:03"))
        assertEquals("Xiaomi", LanScanner.lookupVendorByMac("28:6C:07:AA:BB:CC"))
        assertEquals("Espressif", LanScanner.lookupVendorByMac("24:6F:28:00:11:22"))
        assertEquals("", LanScanner.lookupVendorByMac("FE:ED:FA:CE:00:01"))
        assertEquals("", LanScanner.lookupVendorByMac(""))

        val rawOpenWrt = "HTTP/1.1 200 OK\r\nServer: uhttpd/2.1\r\nContent-Type: text/html\r\n\r\n<html><head><title>OpenWrt - LuCI</title></head></html>"
        val (title1, srv1) = LanScanner.parseHttpBanner(rawOpenWrt)
        assertEquals("OpenWrt - LuCI", title1)
        assertEquals("uhttpd/2.1", srv1)

        val raw404 = "HTTP/1.1 404 Not Found\r\nServer: nginx/1.24.0\r\n\r\n<title>404 Not Found</title>"
        val (title2, srv2) = LanScanner.parseHttpBanner(raw404)
        assertEquals("", title2)
        assertEquals("nginx/1.24.0", srv2)

        assertEquals(
            "OpenWrt",
            LanScanner.inferVendorFromHints("", "", listOf("HTTP"), "OpenWrt - LuCI", "uhttpd"),
        )
        assertEquals(
            "Apple",
            LanScanner.inferVendorFromHints("", "", emptyList(), "", "", openPorts = listOf(62078)),
        )

        val mdnsPkt = LanScanner.buildMdnsPtrQuery(listOf("_airplay._tcp.local", "_ipp._tcp.local"))
        assertTrue(mdnsPkt.size > 24)
        // QDCOUNT == 2
        assertEquals(0, mdnsPkt[4].toInt() and 0xFF)
        assertEquals(2, mdnsPkt[5].toInt() and 0xFF)
        // Last 4 bytes: QTYPE = 0x000C (PTR), QCLASS = 0x8001 (IN | QU)
        assertEquals(0x0C, mdnsPkt[mdnsPkt.size - 3].toInt() and 0xFF)
        assertEquals(0x80, mdnsPkt[mdnsPkt.size - 2].toInt() and 0xFF)
        assertEquals(0x01, mdnsPkt[mdnsPkt.size - 1].toInt() and 0xFF)
    }
}
