package com.yellowdking.runnote.data

import android.content.Context
import android.net.ConnectivityManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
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

data class ProbeResult(
    val ip: String,
    val online: Boolean,
    val latencyMs: Int,
)

/**
 * Pure Kotlin LAN discovery & online probing engine for Android topology editor.
 * Uses ConnectivityManager.getLinkProperties (zero location permission) + concurrent TCP/ICMP probes.
 */
object LanScanner {
    private val IPV4_REGEX = Regex("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$")
    private val DISCOVERY_PORTS: List<Int> = listOf(80, 443, 445)
    private val FINGERPRINT_PORTS: List<Int> = listOf(22, 53, 554, 3389, 5000, 5001, 8080)
    private val PROBE_PORTS: List<Int> = listOf(80, 443, 22, 445, 5000, 5001, 8080, 53, 3389, 554)
    private val VIRTUAL_IFACE_KEYWORDS: List<String> = listOf(
        "tun", "tap", "wg", "tailscale", "clash", "mihomo", "docker", "dummy", "rmnet", "ccmni", "v4-rmnet",
    )

    internal fun isValidIpv4(ip: String): Boolean {
        val m = IPV4_REGEX.matchEntire(ip.trim()) ?: return false
        for (i in 1..4) {
            val octet = m.groupValues[i].toIntOrNull() ?: return false
            if (octet !in 0..255) return false
        }
        return true
    }

    internal fun buildSubnetInfo(
        localIp: String,
        prefixLen: Int = 24,
        gatewayIp: String? = null,
    ): LanSubnetInfo? {
        val cleanIp = localIp.trim()
        if (!isValidIpv4(cleanIp)) return null
        val parts = cleanIp.split(".")
        val prefixIp = "${parts[0]}.${parts[1]}.${parts[2]}"
        val effPrefix = prefixLen.coerceIn(16, 30)
        val cleanGw = gatewayIp?.trim()?.takeIf { isValidIpv4(it) } ?: "$prefixIp.1"
        val cidr = "$prefixIp.0/${if (effPrefix < 24) 24 else effPrefix}"
        return LanSubnetInfo(
            localIp = cleanIp,
            gatewayIp = cleanGw,
            cidr = cidr,
            prefixIp = prefixIp,
        )
    }

    fun detectLocalSubnet(context: Context): LanSubnetInfo? {
        try {
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val network = cm?.activeNetwork
            val linkProps = if (network != null) cm.getLinkProperties(network) else null
            if (linkProps != null) {
                var foundIp: String? = null
                var foundPrefix = 24
                for (la in linkProps.linkAddresses) {
                    val addr = la.address
                    if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                        val host = addr.hostAddress
                        if (!host.isNullOrBlank()) {
                            foundIp = host
                            foundPrefix = la.prefixLength
                            break
                        }
                    }
                }
                if (foundIp != null) {
                    var foundGw: String? = null
                    for (route in linkProps.routes) {
                        val gw = route.gateway
                        if (route.destination.prefixLength == 0 && gw is Inet4Address && !gw.isAnyLocalAddress) {
                            val gwHost = gw.hostAddress
                            if (!gwHost.isNullOrBlank() && gwHost != "0.0.0.0") {
                                foundGw = gwHost
                                break
                            }
                        }
                    }
                    val info = buildSubnetInfo(foundIp, foundPrefix, foundGw)
                    if (info != null) return info
                }
            }
        } catch (_: Exception) {
            // Fall through to NetworkInterface fallback
        }

        return detectViaNetworkInterfaces()
    }

    private fun detectViaNetworkInterfaces(): LanSubnetInfo? {
        return try {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return null
            var fallbackCandidate: Pair<String, Int>? = null
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val nameL = (iface.name ?: "").lowercase()
                val isVirtual = VIRTUAL_IFACE_KEYWORDS.any { nameL.contains(it) }
                for (ia in iface.interfaceAddresses) {
                    val addr = ia.address
                    if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                        val host = addr.hostAddress ?: continue
                        val prefix = ia.networkPrefixLength.toInt().coerceIn(8, 30)
                        if (!isVirtual && addr.isSiteLocalAddress) {
                            return buildSubnetInfo(host, prefix)
                        }
                        if (fallbackCandidate == null && !isVirtual) {
                            fallbackCandidate = host to prefix
                        }
                    }
                }
            }
            fallbackCandidate?.let { (h, p) -> buildSubnetInfo(h, p) }
        } catch (_: Exception) {
            null
        }
    }

    private fun probeTcpPort(ip: String, port: Int, timeoutMs: Int): Int? {
        val t0 = System.nanoTime()
        return try {
            Socket().use { sock ->
                sock.connect(InetSocketAddress(ip, port), timeoutMs)
            }
            ((System.nanoTime() - t0) / 1_000_000L).toInt().coerceAtLeast(1)
        } catch (_: Exception) {
            null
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

    private fun scanSingleHost(ip: String, isGateway: Boolean, isSelf: Boolean): LanDevice? {
        val openPorts = mutableListOf<Int>()
        var bestLatency = Int.MAX_VALUE

        if (isSelf) {
            bestLatency = 1
        } else {
            for (port in DISCOVERY_PORTS) {
                val rtt = probeTcpPort(ip, port, timeoutMs = 120)
                if (rtt != null) {
                    openPorts.add(port)
                    if (rtt < bestLatency) bestLatency = rtt
                }
            }
            if (openPorts.isEmpty()) {
                val icmpRtt = probeReachable(ip, timeoutMs = 240)
                if (icmpRtt != null) {
                    bestLatency = icmpRtt
                } else if (isGateway) {
                    // Always probe gateway's DNS/alt ports before skipping
                    val dnsRtt = probeTcpPort(ip, 53, timeoutMs = 200)
                        ?: probeTcpPort(ip, 8080, timeoutMs = 200)
                    if (dnsRtt != null) {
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
                val rtt = probeTcpPort(ip, port, timeoutMs = 150)
                if (rtt != null) {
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
    ): List<LanDevice> = withContext(Dispatchers.IO) {
        val total = 254
        val scannedCount = AtomicInteger(0)
        val semaphore = Semaphore(48)

        val discovered = coroutineScope {
            (1..total).map { hostNum ->
                val ip = "${subnet.prefixIp}.$hostNum"
                async {
                    val dev = semaphore.withPermit {
                        scanSingleHost(
                            ip = ip,
                            isGateway = ip == subnet.gatewayIp,
                            isSelf = ip == subnet.localIp,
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

        discovered.sortedWith(
            compareBy<LanDevice> { if (it.isGateway) 0 else 1 }
                .thenBy { ipLastOctet(it.ip) }
        )
    }

    private fun probeSingleIp(ip: String): ProbeResult {
        val clean = ip.trim()
        if (!isValidIpv4(clean)) {
            return ProbeResult(ip = clean, online = false, latencyMs = 0)
        }
        val icmpRtt = probeReachable(clean, timeoutMs = 300)
        if (icmpRtt != null) {
            return ProbeResult(ip = clean, online = true, latencyMs = icmpRtt)
        }
        for (port in PROBE_PORTS) {
            val rtt = probeTcpPort(clean, port, timeoutMs = 200)
            if (rtt != null) {
                return ProbeResult(ip = clean, online = true, latencyMs = rtt)
            }
        }
        return ProbeResult(ip = clean, online = false, latencyMs = 0)
    }

    suspend fun probeDevices(ips: List<String>): Map<String, ProbeResult> = withContext(Dispatchers.IO) {
        val uniqueIps = ips.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (uniqueIps.isEmpty()) return@withContext emptyMap()
        val semaphore = Semaphore(32)
        val results = coroutineScope {
            uniqueIps.map { ip ->
                async {
                    semaphore.withPermit {
                        ip to probeSingleIp(ip)
                    }
                }
            }.awaitAll()
        }
        results.toMap()
    }

    private fun ipLastOctet(ip: String): Int =
        ip.substringAfterLast('.', "999").toIntOrNull() ?: 999
}
