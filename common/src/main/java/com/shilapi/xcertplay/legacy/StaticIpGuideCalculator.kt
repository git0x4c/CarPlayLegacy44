package com.shilapi.xcertplay.legacy

import android.app.Activity
import android.app.AlertDialog
import android.widget.ScrollView
import android.widget.TextView
import com.shilapi.xcertplay.AirPlayPersistence
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Collections

/**
 * Discovers the head unit's local AP/LAN IPv4 subnet and calculates an exact iPhone Static-IP
 * configuration (with Router left blank) so iOS keeps 4G/5G cellular internet while connected to
 * an offline car hotspot.
 */
internal object StaticIpGuideCalculator {
    data class LanInterface(
        val interfaceName: String,
        val ipAddress: String,
        val prefixLength: Int,
        val score: Int,
    )

    data class StaticIpRecommendation(
        val headUnitIp: String,
        val suggestedIphoneIp: String,
        val subnetMask: String,
        val interfaceName: String?,
        val detectedLive: Boolean,
    )

    private val EXCLUDED_PREFIXES = listOf("lo", "tun", "rmnet", "ccmni", "ppp", "dummy", "sit", "ip6tnl")

    /** Finds the highest-priority local AP/WLAN IPv4 interface currently up on the head unit. */
    fun findBestLanInterface(): LanInterface? {
        val interfaces = runCatching { NetworkInterface.getNetworkInterfaces() }.getOrNull() ?: return null
        return Collections.list(interfaces)
            .asSequence()
            .filter { iface ->
                runCatching {
                    !iface.isLoopback && iface.isUp &&
                        EXCLUDED_PREFIXES.none { iface.name.startsWith(it, ignoreCase = true) }
                }.getOrDefault(false)
            }
            .flatMap { iface ->
                iface.interfaceAddresses.asSequence().mapNotNull { ia ->
                    val addr = ia.address as? Inet4Address ?: return@mapNotNull null
                    val ip = addr.hostAddress ?: return@mapNotNull null
                    if (addr.isLoopbackAddress) return@mapNotNull null
                    val prefix = ia.networkPrefixLength.toInt().takeIf { it in 8..30 } ?: 24
                    LanInterface(
                        interfaceName = iface.name,
                        ipAddress = ip,
                        prefixLength = prefix,
                        score = scoreInterface(iface.name, addr),
                    )
                }
            }
            .maxByOrNull { it.score }
    }

    /** Pure calculation for tests and offline UI. */
    fun recommend(
        headUnitIp: String?,
        prefixLength: Int = 24,
        interfaceName: String? = null,
    ): StaticIpRecommendation {
        val parsed = headUnitIp?.let(::parseIpv4)
        if (parsed == null) {
            return StaticIpRecommendation(
                headUnitIp = "192.168.43.1",
                suggestedIphoneIp = "192.168.43.66",
                subnetMask = "255.255.255.0",
                interfaceName = null,
                detectedLive = false,
            )
        }
        val mask = prefixToSubnetMask(prefixLength.coerceIn(8, 30))
        val lastOctet = parsed[3]
        // Choose a stable, non-colliding host octet in the same /24 segment.
        val suggestedLast = when {
            lastOctet != 66 -> 66
            else -> 68
        }
        val suggestedIp = "${parsed[0]}.${parsed[1]}.${parsed[2]}.$suggestedLast"
        return StaticIpRecommendation(
            headUnitIp = "${parsed[0]}.${parsed[1]}.${parsed[2]}.${parsed[3]}",
            suggestedIphoneIp = suggestedIp,
            subnetMask = mask,
            interfaceName = interfaceName,
            detectedLive = true,
        )
    }

    fun recommendLive(): StaticIpRecommendation {
        val best = findBestLanInterface()
        return recommend(
            headUnitIp = best?.ipAddress,
            prefixLength = best?.prefixLength ?: 24,
            interfaceName = best?.interfaceName,
        )
    }

    fun prefixToSubnetMask(prefixLength: Int): String {
        val clamped = prefixLength.coerceIn(0, 32)
        val bits = if (clamped == 0) 0L else (0xFFFF_FFFFL shl (32 - clamped)) and 0xFFFF_FFFFL
        return "${(bits ushr 24) and 0xFF}.${(bits ushr 16) and 0xFF}.${(bits ushr 8) and 0xFF}.${bits and 0xFF}"
    }

    private fun parseIpv4(ip: String): IntArray? {
        val parts = ip.trim().split('.')
        if (parts.size != 4) return null
        val out = IntArray(4)
        for (i in 0..3) {
            val v = parts[i].toIntOrNull() ?: return null
            if (v !in 0..255) return null
            out[i] = v
        }
        return out
    }

    private fun scoreInterface(name: String, addr: Inet4Address): Int {
        var score = when {
            name.startsWith("ap", ignoreCase = true) || name.contains("softap", ignoreCase = true) -> 120
            name.startsWith("p2p", ignoreCase = true) -> 90
            name.startsWith("wlan", ignoreCase = true) -> 80
            else -> 20
        }
        val bytes = addr.address
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        when {
            b0 == 192 && b1 == 168 -> score += 30
            addr.isSiteLocalAddress -> score += 20
        }
        return score
    }

    fun showDialog(activity: Activity) {
        val rec = recommendLive()
        val ssid = AirPlayPersistence.loadManualHotspotSsid(activity).ifBlank { "车机热点名称" }
        val sourceNote = if (rec.detectedLive) {
            "已自动检测到本车机热点网段（${rec.interfaceName ?: "AP"}：${rec.headUnitIp}），以下参数可直接照抄："
        } else {
            "当前车机热点未开启，暂按 Android 4.4 默认热点网段（192.168.43.x）推算；若你的车机热点 IP 不同，可先打开热点再进本页刷新："
        }
        val body = buildString {
            appendLine("为什么手机会断网？")
            appendLine("断网老车机开启“车机原厂热点”后，DHCP 会把车机自己设为默认网关。iPhone 连上后默认把流量往车机发，导致地图/音乐无法使用 4G/5G。")
            appendLine()
            appendLine("一劳永逸解决方法（iPhone 静态 IP 留空路由器）：")
            appendLine(sourceNote)
            appendLine()
            appendLine("1. 在 iPhone 打开：设置 → 无线局域网")
            appendLine("2. 找到车机热点「$ssid」，点右侧蓝色圆圈 ⓘ")
            appendLine("3. 向下滑动点「配置 IP」→ 改为「手动」")
            appendLine("4. 按下方参数填写（最重要：路由器必须留空！）：")
            appendLine("   • IP 地址：${rec.suggestedIphoneIp}")
            appendLine("   • 子网掩码：${rec.subnetMask}")
            appendLine("   • 路由器：【留空，千万不要填！】")
            appendLine("5. 点右上角「存储」。设置一次永久记住。")
            appendLine()
            append("提示：如果你的车机支持“本地直连（Wi-Fi Direct）”，也可以在设置里切换为本地直连，同样不抢手机流量；建组失败时会自动回退到车机原厂热点。")
        }
        val tv = TextView(activity).apply {
            text = body
            textSize = 15f
            setTextColor(LegacyUiTheme.TEXT)
            setPadding(LegacyUiTheme.dp(activity, 20), LegacyUiTheme.dp(activity, 16), LegacyUiTheme.dp(activity, 20), LegacyUiTheme.dp(activity, 16))
            setLineSpacing(LegacyUiTheme.dp(activity, 4).toFloat(), 1f)
        }
        AlertDialog.Builder(activity)
            .setTitle("断网车机 · 手机保网向导（4G/5G 不掉线）")
            .setView(ScrollView(activity).apply { addView(tv) })
            .setNeutralButton("刷新网段") { _, _ -> showDialog(activity) }
            .setPositiveButton("知道了", null)
            .show()
    }
}
