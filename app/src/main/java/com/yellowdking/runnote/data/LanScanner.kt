package com.yellowdking.runnote.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.net.ConnectException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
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
    private val DISCOVERY_PORTS: List<Int> = listOf(80, 443, 445)
    private val FINGERPRINT_PORTS: List<Int> = listOf(22, 53, 554, 3389, 5000, 5001, 8080, 62078)
    internal val PROBE_PORTS: List<Int> = listOf(80, 443, 22, 445, 53, 5000, 5001, 8080, 3389, 554, 62078)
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

    private fun scanSingleHost(
        ip: String,
        isGateway: Boolean,
        isSelf: Boolean,
        boundNetwork: Network?,
    ): LanDevice? {
        val openPorts = mutableListOf<Int>()
        var bestLatency = Int.MAX_VALUE
        var sawRefused = false

        if (isSelf) {
            bestLatency = 1
        } else {
            for (port in DISCOVERY_PORTS) {
                val (outcome, rtt) = probeTcpPortDetailed(ip, port, timeoutMs = 120, boundNetwork = boundNetwork)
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

            // Host alive if any discovery port opened, or (on physical LAN) RST received, or ICMP reachable
            val aliveFromRefused = sawRefused && boundNetwork != null
            if (openPorts.isEmpty() && !aliveFromRefused) {
                val icmpRtt = probeReachable(ip, timeoutMs = 240)
                if (icmpRtt != null) {
                    bestLatency = icmpRtt
                } else if (isGateway) {
                    val (dnsOut, dnsRtt) = probeTcpPortDetailed(ip, 53, timeoutMs = 180, boundNetwork = boundNetwork)
                    if (dnsOut == TcpProbeOutcome.OPEN) {
                        openPorts.add(53)
                        bestLatency = dnsRtt
                    } else if (dnsOut == TcpProbeOutcome.REFUSED && boundNetwork != null) {
                        bestLatency = dnsRtt
                    } else {
                        return null
                    }
                } else {
                    return null
                }
            }

            // Host is alive: run quick fingerprint port checks
            for (port in FINGERPRINT_PORTS) {
                val (outcome, rtt) = probeTcpPortDetailed(ip, port, timeoutMs = 140, boundNetwork = boundNetwork)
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
        return LanDevice(
            ip = ip,
            name = name,
            deviceType = deviceType,
            role = role,
            openPorts = sortedPorts,
            latencyMs = latency,
            isGateway = isGateway,
            isSelf = isSelf,
        )
    }

    /**
     * Detect local proxy/VPN hijack floods (e.g. TUN accepting TCP SYN on all ports for every IP).
     * Triggers when >= 30 non-gateway devices expose >= 5 identical open ports.
     */
    fun isLikelyProxyHijack(devices: List<LanDevice>): Boolean {
        val candidates = devices.filter { !it.isGateway && !it.isSelf && it.openPorts.size >= 5 }
        if (candidates.size < 30) return false
        val signatureCounts = HashMap<List<Int>, Int>()
        for (dev in candidates) {
            val sig = dev.openPorts.sorted()
            val cnt = (signatureCounts[sig] ?: 0) + 1
            if (cnt >= 30) return true
            signatureCounts[sig] = cnt
        }
        return false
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
            5000 in ports || 5001 in ports -> "nas" to "网络存储"
            554 in ports -> "iot" to "智能设备"
            3389 in ports -> "pc" to "电脑终端"
            62078 in ports -> "phone" to "移动设备"
            22 in ports && (80 in ports || 443 in ports || 8080 in ports) -> "server" to "服务器"
            445 in ports && 22 in ports -> "nas" to "网络存储"
            445 in ports -> "pc" to "电脑终端"
            53 in ports && (80 in ports || 443 in ports) -> "router" to "路由器"
            80 in ports || 443 in ports || 8080 in ports -> "ap" to "网络设备"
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
            "switch" -> "交换机"
            "firewall" -> "防火墙"
            "server" -> "服务器"
            "nas" -> "NAS"
            "ap" -> "无线 AP"
            "pc" -> "电脑"
            "phone" -> "手机"
            "cloud" -> "外网"
            else -> "设备"
        }
        return "$label .$lastOctet"
    }

    suspend fun scanSubnet(
        subnet: LanSubnetInfo,
        onProgress: (scanned: Int, total: Int) -> Unit = { _, _ -> },
    ): LanScanOutcome = withContext(Dispatchers.IO) {
        val hosts = computeScanHostIps(subnet.localIp, subnet.prefixLen, subnet.gatewayIp)
        if (hosts.isEmpty()) {
            onProgress(0, 0)
            return@withContext LanScanOutcome(emptyList())
        }
        val total = hosts.size
        val scannedCount = AtomicInteger(0)
        val semaphore = Semaphore(48)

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
            return@withContext LanScanOutcome(
                devices = emptyList(),
                warning = PROXY_HIJACK_WARNING,
            )
        }

        val sorted = discovered.sortedWith(
            compareBy<LanDevice> { if (it.isGateway) 0 else 1 }
                .thenBy { ipLastOctet(it.ip) }
        )
        LanScanOutcome(devices = sorted)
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

        // TCP RST confirms host is alive on physical LAN or loopback even with all probed ports closed
        if (minRefusedRtt != Int.MAX_VALUE && (effectiveNetwork != null || clean == "127.0.0.1")) {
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
    ): ProbeResult = withContext(Dispatchers.IO) {
        val boundNet = context?.let {
            try {
                findPhysicalLanNetwork(it)?.first
            } catch (_: Exception) {
                null
            }
        }
        probeSingleIp(ip = ip, boundNetwork = boundNet)
    }

    suspend fun probeDevices(
        ips: List<String>,
        context: Context? = null,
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
                        ip to probeSingleIp(ip = ip, boundNetwork = boundNet)
                    }
                }
            }.awaitAll()
        }
        results.toMap()
    }

    private fun ipLastOctet(ip: String): Int =
        ip.substringAfterLast('.', "999").toIntOrNull() ?: 999
}
