package com.yellowdking.runnote.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.net.ConnectException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

data class LanSubnetInfo(
    val localIp: String,
    val gatewayIp: String,
    val cidr: String,
    val prefixIp: String,
    val prefixLen: Int = 24,
    val ifaceName: String = "",
    val boundNetwork: Network? = null,
)

data class LanDevice(
    val ip: String,
    val name: String,
    val deviceType: String,
    val role: String,
    val openPorts: List<Int>,
    val latencyMs: Int,
    val isGateway: Boolean = false,
    val isSelf: Boolean = false,
    val hostname: String = "",
    val mac: String = "",
    val vendor: String = "",
    val services: List<String> = emptyList(),
)

data class LanScanOutcome(
    val devices: List<LanDevice>,
    val warning: String = "",
)

data class ProbeResult(
    val ip: String,
    val online: Boolean,
    val latencyMs: Int,
    val openPorts: List<Int> = emptyList(),
    val method: String = "",
)

internal enum class TcpProbeOutcome {
    OPEN,
    REFUSED,
    UNREACHABLE,
}

/**
 * Pure Kotlin LAN discovery & online probing engine for Android topology editor.
 * - Strictly prefers physical Wi-Fi / Ethernet networks (filters out VPN TUN & cellular).
 * - Strictly restricts LAN scanning to RFC1918 private ranges (blocks 198.18.0.0/15 Clash fake-IP).
 * - Binds TCP probe sockets to the physical Android Network to bypass local VPN hijacking.
 * - Detects TCP RST (ECONNREFUSED) to identify firewalled phones/PCs and guards against proxy hijack floods.
 */
object LanScanner {
    const val PROXY_HIJACK_WARNING: String = "检测到代理或 VPN 劫持，请关闭 VPN 后重试"

    private val IPV4_REGEX = Regex("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$")
    internal val DISCOVERY_PORTS: List<Int> = listOf(
        22, 53, 80, 443, 445, 631, 5000, 8006, 8080, 8123, 9100, 62078,
    )
    internal val FINGERPRINT_PORTS: List<Int> = listOf(
        548, 554, 3389, 5001, 5900, 8443, 9000, 18620,
    )
    internal val PROBE_PORTS: List<Int> = listOf(
        80, 443, 22, 445, 53, 548, 554, 631, 3389, 5000, 5001, 5900, 8006, 8080, 8123, 8443, 9000, 9100, 18620, 62078,
    )
    private val HTTP_BANNER_PORTS: List<Int> = listOf(80, 8080, 5000, 8006, 8123)
    private val HTML_TITLE_REGEX = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val GENERIC_HTTP_TITLES: Set<String> = setOf(
        "404 not found", "403 forbidden", "401 unauthorized", "400 bad request",
        "301 moved permanently", "302 found", "500 internal server error",
        "502 bad gateway", "503 service unavailable", "error", "document",
        "index of /", "welcome to nginx!", "apache2 ubuntu default page", "iis windows",
    )
    private val MAC_OUI_VENDORS: Map<String, String> = mapOf(
        "00:1C:B3" to "Apple", "3C:22:FB" to "Apple", "A4:83:E7" to "Apple", "F0:18:98" to "Apple",
        "BC:D0:74" to "Apple", "AC:BC:32" to "Apple", "DC:A9:04" to "Apple", "FC:FC:48" to "Apple",
        "00:11:32" to "Synology", "90:09:D0" to "Synology",
        "00:08:9B" to "QNAP", "24:5E:BE" to "QNAP",
        "BC:24:11" to "Proxmox", "52:54:00" to "QEMU/KVM",
        "00:50:56" to "VMware", "00:0C:29" to "VMware", "00:05:69" to "VMware",
        "00:15:5D" to "Hyper-V",
        "B8:27:EB" to "Raspberry Pi", "DC:A6:32" to "Raspberry Pi", "E4:5F:01" to "Raspberry Pi",
        "28:CD:C1" to "Raspberry Pi", "D8:3A:DD" to "Raspberry Pi",
        "24:6F:28" to "Espressif", "30:AE:A4" to "Espressif", "84:CC:A8" to "Espressif",
        "A0:20:A6" to "Espressif", "EC:FA:BC" to "Espressif", "3C:71:BF" to "Espressif",
        "28:6C:07" to "Xiaomi", "64:90:C1" to "Xiaomi", "78:11:DC" to "Xiaomi",
        "50:EC:50" to "Xiaomi", "64:CE:01" to "Xiaomi", "AC:C1:EE" to "Xiaomi",
        "00:E0:FC" to "Huawei", "48:8E:EF" to "Huawei", "70:72:3C" to "Huawei",
        "88:28:B3" to "Huawei", "CC:A2:23" to "Huawei", "E8:CD:2D" to "Huawei",
        "50:C7:BF" to "TP-Link", "EC:08:6B" to "TP-Link", "98:DA:C4" to "TP-Link",
        "B0:95:75" to "TP-Link", "C0:25:E9" to "TP-Link", "F4:F2:6D" to "TP-Link",
        "04:D4:C4" to "ASUS", "2C:FD:A1" to "ASUS", "38:D5:47" to "ASUS",
        "AC:9E:17" to "ASUS", "F0:2F:74" to "ASUS",
        "24:5A:4C" to "Ubiquiti", "74:83:C2" to "Ubiquiti", "80:2A:A8" to "Ubiquiti",
        "F0:9F:C2" to "Ubiquiti", "FC:EC:DA" to "Ubiquiti",
        "48:8F:5A" to "MikroTik", "64:D1:54" to "MikroTik", "B8:69:F4" to "MikroTik",
        "CC:2D:E0" to "MikroTik", "DC:2C:6E" to "MikroTik",
        "00:1B:21" to "Intel", "3C:97:0E" to "Intel", "8C:EC:4B" to "Intel",
        "A4:BF:01" to "Intel", "F8:75:A4" to "Intel",
        "00:E0:4C" to "Realtek", "52:54:4C" to "Realtek", "70:85:C2" to "Realtek",
        "14:FE:B5" to "Dell", "18:66:DA" to "Dell", "F8:B1:56" to "Dell",
        "50:7B:9D" to "Lenovo", "98:FA:9B" to "Lenovo", "E8:6A:64" to "Lenovo",
        "3C:D9:2B" to "HP", "A0:B3:CC" to "HP", "FC:15:B4" to "HP",
        "00:26:AB" to "Epson", "64:EB:8C" to "Epson", "AC:18:26" to "Epson",
        "00:80:77" to "Brother", "30:05:5C" to "Brother",
        "44:19:B6" to "Hikvision", "C0:56:E3" to "Hikvision", "BC:AD:28" to "Hikvision",
        "28:39:5E" to "Samsung", "50:01:BB" to "Samsung", "8C:F5:A3" to "Samsung", "CC:07:AB" to "Samsung",
    )
    private val VIRTUAL_IFACE_KEYWORDS: List<String> = listOf(
        "tun", "tap", "ppp", "wg", "utun", "tailscale", "clash", "mihomo",
        "singbox", "v2ray", "rmnet", "ccmni", "v4-rmnet", "dummy", "veth", "docker", "lo",
    )

    internal fun parseIpv4Octets(ip: String): IntArray? {
        val m = IPV4_REGEX.matchEntire(ip.trim()) ?: return null
        val out = IntArray(4)
        for (i in 0..3) {
            val octet = m.groupValues[i + 1].toIntOrNull() ?: return null
            if (octet !in 0..255) return null
            out[i] = octet
        }
        return out
    }

    internal fun isValidIpv4(ip: String): Boolean = parseIpv4Octets(ip) != null

    /**
     * Strictly allows RFC1918 private LAN IPv4 ranges only:
     * - 10.0.0.0/8
     * - 172.16.0.0/12
     * - 192.168.0.0/16
     * Explicitly rejects 198.18.0.0/15 (Clash/Mihomo fake-IP), 100.64.0.0/10 (CGNAT/Tailscale),
     * 169.254.0.0/16 (link-local), 127.0.0.0/8 (loopback), and public IPs.
     */
    fun isPrivateLanIpv4(ip: String): Boolean {
        val o = parseIpv4Octets(ip) ?: return false
        val a = o[0]
        val b = o[1]
        return when {
            a == 10 -> true
            a == 172 && b in 16..31 -> true
            a == 192 && b == 168 -> true
            else -> false
        }
    }

    internal fun isVirtualInterfaceName(name: String): Boolean {
        val low = name.trim().lowercase()
        if (low.isEmpty()) return false
        return VIRTUAL_IFACE_KEYWORDS.any { kw ->
            if (kw == "lo") low == "lo" else low.contains(kw)
        }
    }

    private fun ipv4ToLong(o: IntArray): Long =
        ((o[0].toLong() and 0xFFL) shl 24) or
            ((o[1].toLong() and 0xFFL) shl 16) or
            ((o[2].toLong() and 0xFFL) shl 8) or
            (o[3].toLong() and 0xFFL)

    private fun longToIpv4(v: Long): String =
        "${(v ushr 24) and 0xFF}.${(v ushr 16) and 0xFF}.${(v ushr 8) and 0xFF}.${v and 0xFF}"

    /**
     * Compute true usable host IPs for scanning:
     * - prefixLen in 24..30: exact CIDR usable host range (e.g. /30 -> 2 hosts, /24 -> 254 hosts).
     * - prefixLen < 24: local /24 slice (254 hosts) plus gatewayIp if outside that /24.
     */
    fun computeScanHostIps(
        localIp: String,
        prefixLen: Int = 24,
        gatewayIp: String? = null,
    ): List<String> {
        val o = parseIpv4Octets(localIp) ?: return emptyList()
        val effPrefix = prefixLen.coerceIn(8, 30)
        val ipVal = ipv4ToLong(o)
        val result = LinkedHashSet<String>()

        if (effPrefix >= 24) {
            val mask = (0xFFFFFFFFL shl (32 - effPrefix)) and 0xFFFFFFFFL
            val netAddr = ipVal and mask
            val bcastAddr = netAddr or (mask.inv() and 0xFFFFFFFFL)
            var cur = netAddr + 1L
            while (cur < bcastAddr) {
                result.add(longToIpv4(cur))
                cur++
            }
        } else {
            val prefix24 = "${o[0]}.${o[1]}.${o[2]}"
            for (h in 1..254) {
                result.add("$prefix24.$h")
            }
            val cleanGw = gatewayIp?.trim().orEmpty()
            if (isPrivateLanIpv4(cleanGw)) {
                result.add(cleanGw)
            }
        }
        return result.toList()
    }

    internal fun buildSubnetInfo(
        localIp: String,
        prefixLen: Int = 24,
        gatewayIp: String? = null,
        ifaceName: String = "",
        boundNetwork: Network? = null,
        requirePrivate: Boolean = true,
    ): LanSubnetInfo? {
        val cleanIp = localIp.trim()
        val o = parseIpv4Octets(cleanIp) ?: return null
        if (requirePrivate && !isPrivateLanIpv4(cleanIp)) return null

        val effPrefix = prefixLen.coerceIn(8, 30)
        val prefixIp = "${o[0]}.${o[1]}.${o[2]}"
        val ipVal = ipv4ToLong(o)

        val cidrPrefix = if (effPrefix >= 24) effPrefix else 24
        val mask = (0xFFFFFFFFL shl (32 - cidrPrefix)) and 0xFFFFFFFFL
        val netAddr = ipVal and mask
        val cidr = "${longToIpv4(netAddr)}/$cidrPrefix"

        val defaultGw = longToIpv4(netAddr + 1L)
        val cleanGw = gatewayIp?.trim()?.takeIf { isPrivateLanIpv4(it) } ?: defaultGw
        return LanSubnetInfo(
            localIp = cleanIp,
            gatewayIp = cleanGw,
            cidr = cidr,
            prefixIp = prefixIp,
            prefixLen = effPrefix,
            ifaceName = ifaceName,
            boundNetwork = boundNetwork,
        )
    }

    /**
     * Parse user-entered manual subnet such as "192.168.1.0/24", "192.168.1.1", "10.0.0.0/24".
     * Strictly requires RFC1918 private LAN IPv4.
     */
    fun parseManualSubnet(input: String, boundNetwork: Network? = null): LanSubnetInfo? {
        val raw = input.trim()
        if (raw.isEmpty()) return null
        val parts = raw.split("/")
        if (parts.size > 2) return null
        val ipPart = parts[0].trim()
        if (!isPrivateLanIpv4(ipPart)) return null
        val prefixLen = if (parts.size == 2) {
            val p = parts[1].trim().toIntOrNull() ?: return null
            if (p !in 16..30) return null
            p
        } else {
            24
        }
        val o = parseIpv4Octets(ipPart) ?: return null
        val cidrPrefix = if (prefixLen >= 24) prefixLen else 24
        val mask = (0xFFFFFFFFL shl (32 - cidrPrefix)) and 0xFFFFFFFFL
        val netAddr = ipv4ToLong(o) and mask
        val gwIp = longToIpv4(netAddr + 1L)
        return buildSubnetInfo(
            localIp = ipPart,
            prefixLen = prefixLen,
            gatewayIp = gwIp,
            ifaceName = "manual",
            boundNetwork = boundNetwork,
            requirePrivate = true,
        )
    }

    @Suppress("DEPRECATION")
    private fun findPhysicalLanNetwork(context: Context): Pair<Network, LanSubnetInfo>? {
        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return null
        val networks = try {
            cm.allNetworks
        } catch (_: Exception) {
            emptyArray()
        }

        var bestCandidate: Pair<Int, Pair<Network, LanSubnetInfo>>? = null
        for (net in networks) {
            val caps = try {
                cm.getNetworkCapabilities(net)
            } catch (_: Exception) {
                null
            } ?: continue

            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) continue

            val isEth = caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
            val isWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
            if (!isEth && !isWifi) continue

            val linkProps = try {
                cm.getLinkProperties(net)
            } catch (_: Exception) {
                null
            } ?: continue

            val ifaceName = linkProps.interfaceName.orEmpty()
            if (isVirtualInterfaceName(ifaceName)) continue

            var foundIp: String? = null
            var foundPrefix = 24
            for (la in linkProps.linkAddresses) {
                val addr = la.address
                if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                    val host = addr.hostAddress.orEmpty()
                    if (isPrivateLanIpv4(host)) {
                        foundIp = host
                        foundPrefix = la.prefixLength
                        break
                    }
                }
            }
            if (foundIp == null) continue

            var foundGw: String? = null
            for (route in linkProps.routes) {
                val gw = route.gateway
                if (route.destination.prefixLength == 0 && gw is Inet4Address && !gw.isAnyLocalAddress) {
                    val gwHost = gw.hostAddress.orEmpty()
                    if (isPrivateLanIpv4(gwHost)) {
                        foundGw = gwHost
                        break
                    }
                }
            }

            val info = buildSubnetInfo(
                localIp = foundIp,
                prefixLen = foundPrefix,
                gatewayIp = foundGw,
                ifaceName = ifaceName,
                boundNetwork = net,
                requirePrivate = true,
            ) ?: continue

            val score = (if (isEth) 100 else 80) +
                (if (foundGw != null) 20 else 0) +
                (if (ifaceName.lowercase().startsWith("wlan") || ifaceName.lowercase().startsWith("eth")) 10 else 0)
            if (bestCandidate == null || score > bestCandidate.first) {
                bestCandidate = score to (net to info)
            }
        }
        return bestCandidate?.second
    }

    fun detectLocalSubnet(context: Context): LanSubnetInfo? {
        try {
            val physical = findPhysicalLanNetwork(context)
            if (physical != null) return physical.second
        } catch (_: Exception) {
            // Fall through to NetworkInterface fallback
        }
        return detectViaNetworkInterfaces()
    }

    private fun detectViaNetworkInterfaces(): LanSubnetInfo? {
        return try {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return null
            var best: Pair<Int, LanSubnetInfo>? = null
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback || iface.isPointToPoint) continue
                val name = iface.name.orEmpty()
                if (isVirtualInterfaceName(name)) continue
                val nameL = name.lowercase()
                for (ia in iface.interfaceAddresses) {
                    val addr = ia.address
                    if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                        val host = addr.hostAddress.orEmpty()
                        if (!isPrivateLanIpv4(host)) continue
                        val prefix = ia.networkPrefixLength.toInt().coerceIn(8, 30)
                        val info = buildSubnetInfo(
                            localIp = host,
                            prefixLen = prefix,
                            ifaceName = name,
                            requirePrivate = true,
                        ) ?: continue
                        val score = when {
                            nameL.startsWith("wlan") -> 100
                            nameL.startsWith("eth") -> 95
                            else -> 50
                        }
                        if (best == null || score > best.first) {
                            best = score to info
                        }
                    }
                }
            }
            best?.second
        } catch (_: Exception) {
            null
        }
    }

    private fun createProbeSocket(boundNetwork: Network?): Socket {
        if (boundNetwork != null) {
            try {
                return boundNetwork.socketFactory.createSocket()
            } catch (_: Exception) {
                val sock = Socket()
                try {
                    boundNetwork.bindSocket(sock)
                } catch (_: Exception) {
                }
                return sock
            }
        }
        return Socket()
    }

    private fun probeTcpPortDetailed(
        ip: String,
        port: Int,
        timeoutMs: Int,
        boundNetwork: Network?,
    ): Pair<TcpProbeOutcome, Int> {
        val t0 = System.nanoTime()
        return try {
            createProbeSocket(boundNetwork).use { sock ->
                sock.connect(InetSocketAddress(ip, port), timeoutMs)
            }
            val rtt = ((System.nanoTime() - t0) / 1_000_000L).toInt().coerceAtLeast(1)
            TcpProbeOutcome.OPEN to rtt
        } catch (ce: ConnectException) {
            val msg = (ce.message ?: "").lowercase()
            val isUnreach = "ehostunreach" in msg ||
                "enetunreach" in msg ||
                "no route to host" in msg ||
                "network is unreachable" in msg
            val isRefused = !isUnreach && ("econnrefused" in msg || "connection refused" in msg)
            if (isRefused) {
                val rtt = ((System.nanoTime() - t0) / 1_000_000L).toInt().coerceAtLeast(1)
                TcpProbeOutcome.REFUSED to rtt
            } else {
                TcpProbeOutcome.UNREACHABLE to 0
            }
        } catch (_: Exception) {
            TcpProbeOutcome.UNREACHABLE to 0
        }
    }

    private fun probeReachable(ip: String, timeoutMs: Int): Int? {
        val t0 = System.nanoTime()
        return try {
            val ok = InetAddress.getByName(ip).isReachable(timeoutMs)
            if (ok) ((System.nanoTime() - t0) / 1_000_000L).toInt().coerceAtLeast(1) else null
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun scanSingleHost(
        ip: String,
        isGateway: Boolean,
        isSelf: Boolean,
        boundNetwork: Network?,
    ): LanDevice? = coroutineScope {
        val openPorts = mutableListOf<Int>()
        var bestLatency = Int.MAX_VALUE
        var sawRefused = false

        if (isSelf) {
            bestLatency = 1
        } else {
            for (chunk in DISCOVERY_PORTS.chunked(6)) {
                val chunkResults = chunk.map { port ->
                    async {
                        port to probeTcpPortDetailed(ip, port, timeoutMs = 180, boundNetwork = boundNetwork)
                    }
                }.awaitAll()
                for ((port, pair) in chunkResults) {
                    val (outcome, rtt) = pair
                    when (outcome) {
                        TcpProbeOutcome.OPEN -> {
                            openPorts.add(port)
                            if (rtt < bestLatency) bestLatency = rtt
                        }
                        TcpProbeOutcome.REFUSED -> {
                            sawRefused = true
                            if (rtt < bestLatency) bestLatency = rtt
                        }
                        TcpProbeOutcome.UNREACHABLE -> Unit
                    }
                }
            }

            // Host alive if any discovery port opened, or RST received on physical/private LAN, or ICMP reachable
            val aliveFromRefused = sawRefused && (boundNetwork != null || isPrivateLanIpv4(ip))
            if (openPorts.isEmpty() && !aliveFromRefused) {
                val icmpRtt = probeReachable(ip, timeoutMs = 240)
                if (icmpRtt != null) {
                    bestLatency = icmpRtt
                } else {
                    return@coroutineScope null
                }
            }

            // Host is alive: run quick fingerprint port checks in parallel
            val fpResults = FINGERPRINT_PORTS.map { port ->
                async {
                    port to probeTcpPortDetailed(ip, port, timeoutMs = 160, boundNetwork = boundNetwork)
                }
            }.awaitAll()
            for ((port, pair) in fpResults) {
                val (outcome, rtt) = pair
                if (outcome == TcpProbeOutcome.OPEN) {
                    openPorts.add(port)
                    if (rtt < bestLatency) bestLatency = rtt
                }
            }
        }

        val sortedPorts = openPorts.distinct().sorted()
        val (deviceType, role) = inferDeviceType(ip, sortedPorts, isGateway = isGateway, isSelf = isSelf)
        val latency = if (bestLatency == Int.MAX_VALUE) 1 else bestLatency
        val name = defaultDeviceName(ip, deviceType, isGateway = isGateway, isSelf = isSelf)
        val services = mapPortsToServices(sortedPorts)
        LanDevice(
            ip = ip,
            name = name,
            deviceType = deviceType,
            role = role,
            openPorts = sortedPorts,
            latencyMs = latency,
            isGateway = isGateway,
            isSelf = isSelf,
            services = services,
        )
    }

    /**
     * Detect local proxy/VPN hijack floods (e.g. TUN accepting TCP SYN on all ports for every IP).
     * Detects >= 30 devices with >= 5 identical open ports, or >= 40 devices with >= 2 identical
     * open ports and uniform ultra-low latency (<= 5ms).
     */
    fun isLikelyProxyHijack(devices: List<LanDevice>): Boolean {
        val candidates5 = devices.filter { !it.isGateway && !it.isSelf && it.openPorts.size >= 5 }
        if (candidates5.size >= 30) {
            val signatureCounts = HashMap<List<Int>, Int>()
            for (dev in candidates5) {
                val sig = dev.openPorts.sorted()
                val cnt = (signatureCounts[sig] ?: 0) + 1
                if (cnt >= 30) return true
                signatureCounts[sig] = cnt
            }
        }
        val candidates2 = devices.filter { !it.isGateway && !it.isSelf && it.openPorts.size in 2..4 }
        if (candidates2.size >= 40) {
            val sigCounts = HashMap<List<Int>, Int>()
            val lowLatCounts = HashMap<List<Int>, Int>()
            for (dev in candidates2) {
                val sig = dev.openPorts.sorted()
                val cnt = (sigCounts[sig] ?: 0) + 1
                sigCounts[sig] = cnt
                if (dev.latencyMs <= 5) {
                    val lcnt = (lowLatCounts[sig] ?: 0) + 1
                    lowLatCounts[sig] = lcnt
                    if (lcnt >= 40) return true
                }
            }
        }
        return false
    }

    internal fun mapPortsToServices(openPorts: List<Int>): List<String> {
        val svcs = LinkedHashSet<String>()
        for (p in openPorts) {
            when (p) {
                22 -> svcs.add("SSH")
                53 -> svcs.add("DNS")
                80 -> svcs.add("HTTP")
                443, 8443 -> svcs.add("HTTPS")
                445 -> svcs.add("SMB")
                548 -> svcs.add("AFP")
                554 -> svcs.add("RTSP")
                631 -> svcs.add("IPP")
                3389 -> svcs.add("RDP")
                5000, 5001 -> svcs.add("DSM")
                5900 -> svcs.add("VNC")
                8006 -> svcs.add("PVE")
                8080 -> svcs.add("HTTP-Alt")
                8123 -> svcs.add("HomeAssistant")
                9000 -> svcs.add("Portainer")
                9100 -> svcs.add("JetDirect")
                18620 -> svcs.add("RunNote-OCR")
                62078 -> svcs.add("Apple-Device")
            }
        }
        return svcs.toList()
    }

    internal fun inferDeviceType(
        ip: String,
        openPorts: List<Int>,
        isGateway: Boolean,
        isSelf: Boolean,
    ): Pair<String, String> {
        if (isGateway) return "router" to "网关路由"
        if (isSelf) return "phone" to "本机"
        val ports = openPorts.toSet()
        return when {
            9100 in ports || 631 in ports -> "printer" to "打印机"
            5000 in ports || 5001 in ports || 548 in ports -> "nas" to "网络存储"
            8006 in ports || 9000 in ports -> "server" to "服务器"
            8123 in ports || 554 in ports -> "iot" to "智能设备"
            3389 in ports || 5900 in ports -> "pc" to "电脑终端"
            62078 in ports -> "phone" to "移动设备"
            22 in ports && (80 in ports || 443 in ports || 8080 in ports || 8443 in ports) -> "server" to "服务器"
            445 in ports && 22 in ports -> "nas" to "网络存储"
            445 in ports -> "pc" to "电脑终端"
            53 in ports && (80 in ports || 443 in ports) -> "router" to "路由器"
            80 in ports || 443 in ports || 8080 in ports || 8443 in ports -> "ap" to "网络设备"
            22 in ports -> "server" to "主机"
            else -> "iot" to "局域网设备"
        }
    }

    internal fun defaultDeviceName(
        ip: String,
        deviceType: String,
        isGateway: Boolean,
        isSelf: Boolean,
    ): String {
        if (isGateway) return "主路由器"
        if (isSelf) return "本机"
        val lastOctet = ip.substringAfterLast('.', ip)
        val label = when (deviceType) {
            "router" -> "路由器"
            "modem" -> "光猫"
            "switch" -> "交换机"
            "firewall" -> "防火墙"
            "server" -> "服务器"
            "nas" -> "NAS"
            "ap" -> "无线 AP"
            "pc" -> "电脑"
            "phone" -> "手机"
            "printer" -> "打印机"
            "cloud" -> "外网"
            else -> "设备"
        }
        return "$label .$lastOctet"
    }

    suspend fun scanSubnet(
        subnet: LanSubnetInfo,
        onProgress: (scanned: Int, total: Int) -> Unit,
    ): LanScanOutcome = scanSubnet(subnet = subnet, context = null, onProgress = onProgress)

    suspend fun scanSubnet(
        subnet: LanSubnetInfo,
        context: Context? = null,
        onProgress: (scanned: Int, total: Int) -> Unit = { _, _ -> },
    ): LanScanOutcome = withContext(Dispatchers.IO) {
        val hosts = computeScanHostIps(subnet.localIp, subnet.prefixLen, subnet.gatewayIp)
        if (hosts.isEmpty()) {
            onProgress(0, 0)
            return@withContext LanScanOutcome(emptyList())
        }
        val total = hosts.size
        val scannedCount = AtomicInteger(0)
        val semaphore = Semaphore(36)

        val multicastLock = acquireMulticastLock(context)
        try {
            val ssdpDeferred = async { querySsdpHints(subnet.boundNetwork) }
            val nbDeferred = async { scanSubnetNetBios(hosts, subnet.boundNetwork) }
            val mdnsDeferred = async { queryMdnsHints(subnet.boundNetwork) }
            val discovered = coroutineScope {
                hosts.map { ip ->
                    async {
                        val dev = semaphore.withPermit {
                            scanSingleHost(
                                ip = ip,
                                isGateway = ip == subnet.gatewayIp,
                                isSelf = subnet.ifaceName != "manual" && ip == subnet.localIp,
                                boundNetwork = subnet.boundNetwork,
                            )
                        }
                        val done = scannedCount.incrementAndGet()
                        if (done % 8 == 0 || done == total) {
                            onProgress(done, total)
                        }
                        dev
                    }
                }.awaitAll().filterNotNull()
            }

            if (isLikelyProxyHijack(discovered)) {
                ssdpDeferred.cancel()
                nbDeferred.cancel()
                mdnsDeferred.cancel()
                return@withContext LanScanOutcome(
                    devices = emptyList(),
                    warning = PROXY_HIJACK_WARNING,
                )
            }

            val ssdpMap = runCatching { ssdpDeferred.await() }.getOrDefault(emptyMap())
            val nbMap = runCatching { nbDeferred.await() }.getOrDefault(emptyMap())
            val mdnsMap = runCatching { mdnsDeferred.await() }.getOrDefault(emptyMap())

            // Merge UDP-only responders (SSDP / NetBIOS / mDNS) that dropped TCP/ICMP probes
            val hostSet = hosts.toHashSet()
            val mergedDevices = ArrayList<LanDevice>(discovered.size + 16)
            val seenIps = HashSet<String>(discovered.size + 16)
            for (dev in discovered) {
                if (seenIps.add(dev.ip)) {
                    mergedDevices.add(dev)
                }
            }
            val udpResponderIps = LinkedHashSet<String>()
            udpResponderIps.addAll(ssdpMap.keys)
            udpResponderIps.addAll(nbMap.keys)
            udpResponderIps.addAll(mdnsMap.keys)
            for (udpIp in udpResponderIps) {
                if (udpIp in hostSet && seenIps.add(udpIp)) {
                    val isGw = udpIp == subnet.gatewayIp
                    val isSelf = subnet.ifaceName != "manual" && udpIp == subnet.localIp
                    val (devType, role) = inferDeviceType(udpIp, emptyList(), isGateway = isGw, isSelf = isSelf)
                    val baseName = defaultDeviceName(udpIp, devType, isGateway = isGw, isSelf = isSelf)
                    mergedDevices.add(
                        LanDevice(
                            ip = udpIp,
                            name = baseName,
                            deviceType = devType,
                            role = role,
                            openPorts = emptyList(),
                            latencyMs = 5,
                            isGateway = isGw,
                            isSelf = isSelf,
                            services = emptyList(),
                        )
                    )
                }
            }

            val enriched = enrichDevicesWithDiscovery(
                devices = mergedDevices,
                ssdpMap = ssdpMap,
                nbMap = nbMap,
                mdnsMap = mdnsMap,
                boundNetwork = subnet.boundNetwork,
            )

            val sorted = enriched.sortedWith(
                compareBy<LanDevice> { if (it.isGateway) 0 else 1 }
                    .thenBy { ipLastOctet(it.ip) }
            )
            LanScanOutcome(devices = sorted)
        } finally {
            releaseMulticastLock(multicastLock)
        }
    }

    private fun acquireMulticastLock(context: Context?): WifiManager.MulticastLock? {
        if (context == null) return null
        return try {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                ?: return null
            wm.createMulticastLock("runnote_lan_scan").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun releaseMulticastLock(lock: WifiManager.MulticastLock?) {
        if (lock == null) return
        try {
            if (lock.isHeld) lock.release()
        } catch (_: Throwable) {
        }
    }

    internal fun lookupVendorByMac(mac: String): String {
        val norm = mac.trim().uppercase().replace('-', ':')
        if (norm.length < 8) return ""
        val prefix = norm.substring(0, 8)
        return MAC_OUI_VENDORS[prefix].orEmpty()
    }

    internal fun parseHttpBanner(rawResponse: String): Pair<String, String> {
        if (rawResponse.isBlank()) return "" to ""
        var serverHeader = ""
        for (line in rawResponse.lineSequence().take(32)) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) break
            if (trimmed.startsWith("Server:", ignoreCase = true)) {
                serverHeader = trimmed.substringAfter(':').trim().take(36)
            }
        }
        val rawTitle = HTML_TITLE_REGEX.find(rawResponse)?.groupValues?.getOrNull(1).orEmpty()
        val cleanTitle = rawTitle
            .replace(Regex("\\s+"), " ")
            .replace("&amp;", "&")
            .replace("&ndash;", "-")
            .replace("&mdash;", "-")
            .replace("&#8211;", "-")
            .trim()
        val filteredTitle = if (cleanTitle.isEmpty() || cleanTitle.lowercase() in GENERIC_HTTP_TITLES) {
            ""
        } else {
            cleanTitle.take(32)
        }
        return filteredTitle to serverHeader
    }

    private fun grabHttpBanner(
        ip: String,
        openPorts: List<Int>,
        boundNetwork: Network?,
    ): Pair<String, String> {
        val targetPort = HTTP_BANNER_PORTS.firstOrNull { it in openPorts } ?: return "" to ""
        val sock = try {
            boundNetwork?.socketFactory?.createSocket() ?: Socket()
        } catch (_: Exception) {
            Socket()
        }
        return try {
            sock.soTimeout = 300
            sock.connect(InetSocketAddress(ip, targetPort), 260)
            val req = "GET / HTTP/1.1\r\nHost: $ip\r\nUser-Agent: RunNote/1.3\r\nConnection: close\r\n\r\n"
            sock.getOutputStream().write(req.toByteArray(StandardCharsets.US_ASCII))
            sock.getOutputStream().flush()
            val buf = ByteArray(4096)
            val inp = sock.getInputStream()
            var totalRead = 0
            while (totalRead < buf.size) {
                val n = try {
                    inp.read(buf, totalRead, buf.size - totalRead)
                } catch (_: Exception) {
                    -1
                }
                if (n <= 0) break
                totalRead += n
            }
            if (totalRead <= 0) "" to ""
            else parseHttpBanner(String(buf, 0, totalRead, StandardCharsets.UTF_8))
        } catch (_: Throwable) {
            "" to ""
        } finally {
            try {
                sock.close()
            } catch (_: Exception) {
            }
        }
    }

    internal fun inferVendorFromHints(
        mac: String,
        hostname: String,
        services: List<String>,
        httpTitle: String,
        httpServer: String,
        openPorts: List<Int> = emptyList(),
    ): String {
        val macVendor = lookupVendorByMac(mac)
        if (macVendor.isNotBlank()) return macVendor
        val combined = "$hostname ${services.joinToString(" ")} $httpTitle $httpServer".lowercase()
        return when {
            "synology" in combined || "diskstation" in combined -> "Synology"
            "qnap" in combined -> "QNAP"
            "proxmox" in combined -> "Proxmox"
            "home assistant" in combined || "homeassistant" in combined -> "Home Assistant"
            "openwrt" in combined || "luci" in combined -> "OpenWrt"
            "ikuai" in combined -> "iKuai"
            "routeros" in combined || "mikrotik" in combined -> "MikroTik"
            "ubnt" in combined || "unifi" in combined || "ubiquiti" in combined -> "Ubiquiti"
            "xiaomi" in combined || "miwifi" in combined || "miio" in combined -> "Xiaomi"
            "huawei" in combined || "harmony" in combined -> "Huawei"
            "tp-link" in combined || "tplink" in combined -> "TP-Link"
            "asus" in combined -> "ASUS"
            "airplay" in combined || "apple-link" in combined || "iphone" in combined || "ipad" in combined || "macbook" in combined || 62078 in openPorts -> "Apple"
            "epson" in combined -> "Epson"
            "brother" in combined -> "Brother"
            "canon" in combined -> "Canon"
            "hikvision" in combined -> "Hikvision"
            else -> ""
        }
    }

    private fun roleForDeviceType(deviceType: String): String = when (deviceType) {
        "router" -> "路由器"
        "modem" -> "光猫"
        "switch" -> "交换机"
        "firewall" -> "防火墙"
        "server" -> "服务器"
        "nas" -> "网络存储"
        "ap" -> "网络设备"
        "pc" -> "电脑终端"
        "phone" -> "移动设备"
        "printer" -> "打印机"
        else -> "智能设备"
    }

    private suspend fun enrichDevicesWithDiscovery(
        devices: List<LanDevice>,
        ssdpMap: Map<String, List<String>>,
        nbMap: Map<String, Pair<String, String>> = emptyMap(),
        mdnsMap: Map<String, List<String>> = emptyMap(),
        boundNetwork: Network? = null,
    ): List<LanDevice> = coroutineScope {
        if (devices.isEmpty()) return@coroutineScope emptyList()
        val semaphore = Semaphore(16)
        devices.map { dev ->
            async {
                semaphore.withPermit {
                    val nb = nbMap[dev.ip] ?: if (445 in dev.openPorts) queryNetBiosInfo(dev.ip, boundNetwork) else null
                    val ptrHost = if (nb?.first.isNullOrBlank()) resolvePtrHostname(dev.ip) else ""
                    val hostname = nb?.first?.takeIf { it.isNotBlank() } ?: ptrHost
                    val mac = nb?.second.orEmpty()
                    val (httpTitle, httpServer) = grabHttpBanner(dev.ip, dev.openPorts, boundNetwork)
                    val ssdpHints = ssdpMap[dev.ip].orEmpty()
                    val mdnsHints = mdnsMap[dev.ip].orEmpty()
                    val serverToken = httpServer.split(' ', '/').firstOrNull { it.length >= 3 }.orEmpty()
                    val combinedServices = buildList {
                        addAll(dev.services)
                        addAll(ssdpHints)
                        addAll(mdnsHints)
                        if (serverToken.isNotBlank()) add(serverToken)
                    }.distinct()
                    val vendor = inferVendorFromHints(
                        mac = mac,
                        hostname = hostname,
                        services = combinedServices,
                        httpTitle = httpTitle,
                        httpServer = httpServer,
                        openPorts = dev.openPorts,
                    )
                    val refinedType = refineDeviceType(dev, hostname, combinedServices, httpTitle, vendor)
                    val refinedRole = if (refinedType != dev.deviceType && !dev.isGateway && !dev.isSelf) {
                        roleForDeviceType(refinedType)
                    } else {
                        dev.role
                    }
                    val lastOctet = dev.ip.substringAfterLast('.', dev.ip)
                    val refinedName = when {
                        dev.isGateway -> dev.name
                        dev.isSelf -> dev.name
                        hostname.isNotBlank() -> hostname
                        httpTitle.isNotBlank() -> httpTitle
                        vendor.isNotBlank() -> "$vendor .$lastOctet"
                        refinedType != dev.deviceType -> defaultDeviceName(dev.ip, refinedType, false, false)
                        else -> dev.name
                    }
                    dev.copy(
                        name = refinedName,
                        deviceType = refinedType,
                        role = refinedRole,
                        hostname = hostname,
                        mac = mac,
                        vendor = vendor,
                        services = combinedServices,
                    )
                }
            }
        }.awaitAll()
    }

    private fun refineDeviceType(
        dev: LanDevice,
        hostname: String,
        services: List<String>,
        httpTitle: String = "",
        vendor: String = "",
    ): String {
        if (dev.isGateway || dev.isSelf) return dev.deviceType
        val combined = "$hostname ${services.joinToString(" ")} $httpTitle $vendor".lowercase()
        return when {
            "printer" in combined || "ipp" in combined || "epson" in combined || "canon" in combined || "brother" in combined || ("hp" in combined && "jet" in combined) -> "printer"
            "synology" in combined || "diskstation" in combined || "qnap" in combined || "nas" in combined || "truenas" in combined -> "nas"
            "modem" in combined || "ont" in combined || "gpon" in combined -> "modem"
            "openwrt" in combined || "routeros" in combined || "mikrotik" in combined || "ikuai" in combined -> "router"
            "proxmox" in combined || "esxi" in combined || "vmware" in combined || "qemu" in combined || "ubuntu" in combined || "debian" in combined -> "server"
            "iphone" in combined || "ipad" in combined || "apple-link" in combined || "android" in combined || "pixel" in combined -> "phone"
            "homeassistant" in combined || "home assistant" in combined || "homekit" in combined || "googlecast" in combined || "espressif" in combined || "tuya" in combined || "miio" in combined -> "iot"
            else -> dev.deviceType
        }
    }

    private val NETBIOS_NBSTAT_QUERY = byteArrayOf(
        0xA2.toByte(), 0x48, 0x00, 0x00, 0x00, 0x01, 0x00, 0x00,
        0x00, 0x00, 0x00, 0x00, 0x20, 0x43, 0x4B, 0x41,
        0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41,
        0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41,
        0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41,
        0x41, 0x41, 0x41, 0x41, 0x41, 0x00, 0x00, 0x21,
        0x00, 0x01,
    )

    private val ptrDnsPool = ThreadPoolExecutor(
        8,
        8,
        30L,
        TimeUnit.SECONDS,
        LinkedBlockingQueue(64),
    ) { r ->
        Thread(r, "lan-ptr-dns").apply { isDaemon = true }
    }.apply {
        allowCoreThreadTimeOut(true)
    }

    private fun openBoundDatagramSocket(boundNetwork: Network?): DatagramSocket? {
        return try {
            DatagramSocket().also { sock ->
                runCatching { boundNetwork?.bindSocket(sock) }
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun scanSubnetNetBios(
        hosts: List<String>,
        boundNetwork: Network? = null,
    ): Map<String, Pair<String, String>> {
        if (hosts.isEmpty()) return emptyMap()
        val out = HashMap<String, Pair<String, String>>()
        val sock = openBoundDatagramSocket(boundNetwork) ?: return emptyMap()
        try {
            sock.soTimeout = 180
            for (ip in hosts) {
                try {
                    val addr = InetAddress.getByName(ip)
                    sock.send(DatagramPacket(NETBIOS_NBSTAT_QUERY, NETBIOS_NBSTAT_QUERY.size, addr, 137))
                } catch (_: Throwable) {
                }
            }
            val deadline = System.currentTimeMillis() + 360L
            val buf = ByteArray(1024)
            while (System.currentTimeMillis() < deadline) {
                val resp = DatagramPacket(buf, buf.size)
                val received = try {
                    sock.receive(resp)
                    true
                } catch (_: Throwable) {
                    false
                }
                if (!received) break
                val senderIp = resp.address?.hostAddress
                if (!senderIp.isNullOrBlank()) {
                    val parsed = parseNetBiosResponse(buf, resp.length)
                    if (parsed != null) {
                        out[senderIp] = parsed
                    }
                }
            }
        } finally {
            try {
                sock.close()
            } catch (_: Throwable) {
            }
        }
        return out
    }

    internal fun queryNetBiosInfo(ip: String, boundNetwork: Network? = null): Pair<String, String>? {
        val sock = openBoundDatagramSocket(boundNetwork) ?: return null
        return try {
            sock.soTimeout = 220
            val addr = InetAddress.getByName(ip)
            sock.send(DatagramPacket(NETBIOS_NBSTAT_QUERY, NETBIOS_NBSTAT_QUERY.size, addr, 137))
            val buf = ByteArray(1024)
            val resp = DatagramPacket(buf, buf.size)
            sock.receive(resp)
            parseNetBiosResponse(buf, resp.length)
        } catch (_: Throwable) {
            null
        } finally {
            try {
                sock.close()
            } catch (_: Throwable) {
            }
        }
    }

    internal fun parseNetBiosResponse(buf: ByteArray, len: Int): Pair<String, String>? {
        if (len < 57) return null
        val numNames = buf[56].toInt() and 0xFF
        var offset = 57
        var hostname = ""
        for (i in 0 until numNames) {
            if (offset + 18 > len) break
            val rawName = String(buf, offset, 15, StandardCharsets.US_ASCII).trim()
            val suffix = buf[offset + 15].toInt() and 0xFF
            val flags = ((buf[offset + 16].toInt() and 0xFF) shl 8) or (buf[offset + 17].toInt() and 0xFF)
            val isGroup = (flags and 0x8000) != 0
            if (!isGroup && (suffix == 0x00 || suffix == 0x20) && rawName.isNotBlank() && hostname.isEmpty()) {
                hostname = rawName
            }
            offset += 18
        }
        var mac = ""
        if (offset + 6 <= len) {
            val macBytes = (0 until 6).map { "%02X".format(buf[offset + it].toInt() and 0xFF) }
            val macCandidate = macBytes.joinToString(":")
            if (macCandidate != "00:00:00:00:00:00") {
                mac = macCandidate
            }
        }
        return if (hostname.isNotEmpty() || mac.isNotEmpty()) hostname to mac else null
    }

    private fun resolvePtrHostname(ip: String, timeoutMs: Long = 450L): String {
        val fut = try {
            CompletableFuture.supplyAsync({
                try {
                    val host = InetAddress.getByName(ip).canonicalHostName
                    if (host != ip && host.isNotBlank()) host.substringBefore('.') else ""
                } catch (_: Throwable) {
                    ""
                }
            }, ptrDnsPool)
        } catch (_: Throwable) {
            return ""
        }
        return try {
            fut.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: Throwable) {
            fut.cancel(true)
            ""
        }
    }

    internal fun buildMdnsPtrQuery(services: List<String>): ByteArray {
        val out = java.io.ByteArrayOutputStream(256)
        // 12-byte DNS header: ID=0, Flags=0, QDCOUNT=services.size
        out.write(0x00); out.write(0x00)
        out.write(0x00); out.write(0x00)
        out.write((services.size ushr 8) and 0xFF); out.write(services.size and 0xFF)
        out.write(0x00); out.write(0x00)
        out.write(0x00); out.write(0x00)
        out.write(0x00); out.write(0x00)
        for (svc in services) {
            for (label in svc.split('.')) {
                if (label.isNotEmpty()) {
                    val b = label.toByteArray(StandardCharsets.US_ASCII)
                    out.write(b.size and 0x3F)
                    out.write(b)
                }
            }
            out.write(0x00)
            // QTYPE = PTR (12), QCLASS = IN | QU (0x8001) so responders reply via unicast
            out.write(0x00); out.write(0x0C)
            out.write(0x80); out.write(0x01)
        }
        return out.toByteArray()
    }

    private fun queryMdnsHints(boundNetwork: Network? = null): Map<String, List<String>> {
        val out = ConcurrentHashMap<String, MutableSet<String>>()
        val services = listOf(
            "_services._dns-sd._udp.local",
            "_airplay._tcp.local",
            "_companion-link._tcp.local",
            "_ipp._tcp.local",
            "_googlecast._tcp.local",
            "_hap._tcp.local",
        )
        val query = buildMdnsPtrQuery(services)
        val sock = openBoundDatagramSocket(boundNetwork) ?: return emptyMap()
        try {
            sock.soTimeout = 320
            val group = InetAddress.getByName("224.0.0.251")
            sock.send(DatagramPacket(query, query.size, group, 5353))
            val deadline = System.currentTimeMillis() + 450L
            val buf = ByteArray(1536)
            while (System.currentTimeMillis() < deadline) {
                val pkt = DatagramPacket(buf, buf.size)
                val received = try {
                    sock.receive(pkt)
                    true
                } catch (_: Throwable) {
                    false
                }
                if (!received) break
                val senderIp = pkt.address?.hostAddress
                if (!senderIp.isNullOrBlank()) {
                    val ascii = String(buf, 0, pkt.length, StandardCharsets.ISO_8859_1).lowercase()
                    val hints = out.computeIfAbsent(senderIp) { LinkedHashSet() }
                    when {
                        "_airplay" in ascii -> hints.add("AirPlay")
                        "_companion-link" in ascii -> hints.add("Apple-Link")
                        "_ipp" in ascii -> hints.add("IPP")
                        "_googlecast" in ascii -> hints.add("GoogleCast")
                        "_hap" in ascii -> hints.add("HomeKit")
                        "_smb" in ascii -> hints.add("SMB")
                        else -> hints.add("mDNS")
                    }
                }
            }
        } catch (_: Throwable) {
        } finally {
            try {
                sock.close()
            } catch (_: Throwable) {
            }
        }
        return out.mapValues { it.value.toList() }
    }

    private fun querySsdpHints(boundNetwork: Network? = null): Map<String, List<String>> {
        val out = ConcurrentHashMap<String, MutableSet<String>>()
        val msg = (
            "M-SEARCH * HTTP/1.1\r\n" +
                "HOST: 239.255.255.250:1900\r\n" +
                "MAN: \"ssdp:discover\"\r\n" +
                "MX: 1\r\n" +
                "ST: ssdp:all\r\n\r\n"
            ).toByteArray(StandardCharsets.US_ASCII)
        val sock = openBoundDatagramSocket(boundNetwork) ?: return emptyMap()
        try {
            sock.soTimeout = 650
            val group = InetAddress.getByName("239.255.255.250")
            sock.send(DatagramPacket(msg, msg.size, group, 1900))
            val deadline = System.currentTimeMillis() + 720L
            val buf = ByteArray(1536)
            while (System.currentTimeMillis() < deadline) {
                val pkt = DatagramPacket(buf, buf.size)
                val received = try {
                    sock.receive(pkt)
                    true
                } catch (_: Throwable) {
                    false
                }
                if (!received) break
                val senderIp = pkt.address?.hostAddress
                if (!senderIp.isNullOrBlank()) {
                    val text = String(buf, 0, pkt.length, StandardCharsets.UTF_8)
                    val serverLine = text.lineSequence()
                        .firstOrNull { it.startsWith("SERVER:", ignoreCase = true) }
                        ?.substringAfter(':', "")
                        ?.trim()
                        .orEmpty()
                    if (serverLine.isNotBlank()) {
                        val token = serverLine.split(' ', '/').firstOrNull { it.length >= 2 } ?: "UPnP"
                        out.computeIfAbsent(senderIp) { LinkedHashSet() }.add(token)
                    } else {
                        out.computeIfAbsent(senderIp) { LinkedHashSet() }.add("UPnP")
                    }
                }
            }
        } catch (_: Throwable) {
        } finally {
            try {
                sock.close()
            } catch (_: Throwable) {
            }
        }
        return out.mapValues { it.value.toList() }
    }

    internal suspend fun probeSingleIp(
        ip: String,
        boundNetwork: Network? = null,
        ports: List<Int> = PROBE_PORTS,
    ): ProbeResult = withContext(Dispatchers.IO) {
        val clean = ip.trim()
        if (!isValidIpv4(clean)) {
            return@withContext ProbeResult(ip = clean, online = false, latencyMs = 0)
        }
        val effectiveNetwork = if (clean == "127.0.0.1" || !isPrivateLanIpv4(clean)) null else boundNetwork

        val portResults = coroutineScope {
            ports.map { port ->
                async {
                    port to probeTcpPortDetailed(clean, port, timeoutMs = 220, boundNetwork = effectiveNetwork)
                }
            }.awaitAll()
        }

        val openPorts = mutableListOf<Int>()
        var minOpenRtt = Int.MAX_VALUE
        var minRefusedRtt = Int.MAX_VALUE
        for ((port, pair) in portResults) {
            val (outcome, rtt) = pair
            when (outcome) {
                TcpProbeOutcome.OPEN -> {
                    openPorts.add(port)
                    if (rtt < minOpenRtt) minOpenRtt = rtt
                }
                TcpProbeOutcome.REFUSED -> {
                    if (rtt < minRefusedRtt) minRefusedRtt = rtt
                }
                TcpProbeOutcome.UNREACHABLE -> Unit
            }
        }

        if (openPorts.isNotEmpty()) {
            return@withContext ProbeResult(
                ip = clean,
                online = true,
                latencyMs = minOpenRtt.coerceAtLeast(1),
                openPorts = openPorts.sorted(),
                method = "TCP",
            )
        }

        // TCP RST confirms host is alive on physical/private LAN or loopback even with all probed ports closed
        if (minRefusedRtt != Int.MAX_VALUE && (effectiveNetwork != null || clean == "127.0.0.1" || isPrivateLanIpv4(clean))) {
            return@withContext ProbeResult(
                ip = clean,
                online = true,
                latencyMs = minRefusedRtt.coerceAtLeast(1),
                openPorts = emptyList(),
                method = "TCP",
            )
        }

        val icmpRtt = probeReachable(clean, timeoutMs = 280)
        if (icmpRtt != null) {
            return@withContext ProbeResult(
                ip = clean,
                online = true,
                latencyMs = icmpRtt,
                openPorts = emptyList(),
                method = "ICMP",
            )
        }

        ProbeResult(ip = clean, online = false, latencyMs = 0, openPorts = emptyList(), method = "")
    }

    suspend fun probeSingleDevice(
        ip: String,
        context: Context? = null,
        extraPorts: List<Int> = emptyList(),
    ): ProbeResult = withContext(Dispatchers.IO) {
        val boundNet = context?.let {
            try {
                findPhysicalLanNetwork(it)?.first
            } catch (_: Exception) {
                null
            }
        }
        val mergedPorts = (PROBE_PORTS + extraPorts.filter { it in 1..65535 }).distinct()
        probeSingleIp(ip = ip, boundNetwork = boundNet, ports = mergedPorts)
    }

    suspend fun probeDevices(
        ips: List<String>,
        context: Context? = null,
        extraPortsByIp: Map<String, List<Int>> = emptyMap(),
    ): Map<String, ProbeResult> = withContext(Dispatchers.IO) {
        val uniqueIps = ips.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (uniqueIps.isEmpty()) return@withContext emptyMap()
        val boundNet = context?.let {
            try {
                findPhysicalLanNetwork(it)?.first
            } catch (_: Exception) {
                null
            }
        }
        val semaphore = Semaphore(24)
        val results = coroutineScope {
            uniqueIps.map { ip ->
                async {
                    semaphore.withPermit {
                        val extra = extraPortsByIp[ip].orEmpty().filter { it in 1..65535 }
                        val mergedPorts = if (extra.isEmpty()) PROBE_PORTS else (PROBE_PORTS + extra).distinct()
                        ip to probeSingleIp(ip = ip, boundNetwork = boundNet, ports = mergedPorts)
                    }
                }
            }.awaitAll()
        }
        results.toMap()
    }

    private fun ipLastOctet(ip: String): Int =
        ip.substringAfterLast('.', "999").toIntOrNull() ?: 999
}
