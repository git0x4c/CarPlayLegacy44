package com.shilapi.xcertplay.legacy

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Bitmap
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.shilapi.xcertplay.AirPlayPersistence
import java.net.InetAddress

/**
 * Displays an offline QR code and URL for [OfflineLanCompanionServer] so the driver can download
 * diagnostic reports, push APK updates, and sync the head unit clock from their phone over the
 * car hotspot LAN — zero internet and zero U-disk required.
 */
internal object LanCompanionDialog {
    fun show(activity: Activity, onClockSyncedUi: () -> Unit = {}) {
        val lan = StaticIpGuideCalculator.findBestLanInterface()
        val bindIp = lan?.ipAddress
        val displayIp = bindIp ?: "192.168.43.1"
        val appContext = activity.applicationContext

        var server: OfflineLanCompanionServer? = null
        var qrBitmap: Bitmap? = null
        val statusView = TextView(activity).apply {
            text = "正在启动局域网助手…"
            textSize = 14f
            setTextColor(LegacyUiTheme.OK)
        }

        val startedPort = runCatching {
            val instance = OfflineLanCompanionServer(
                context = appContext,
                bindAddress = bindIp?.let { InetAddress.getByName(it) },
                onClockSynced = { formatted ->
                    activity.runOnUiThread {
                        if (!activity.isFinishing) {
                            statusView.text = "✓ 已通过手机自动校准时间：$formatted"
                            onClockSyncedUi()
                        }
                    }
                },
                onApkUploaded = { uploaded ->
                    activity.runOnUiThread {
                        if (!activity.isFinishing) {
                            statusView.text = "✓ 收到新版 APK（${uploaded.sizeBytes / 1024} KB），正在唤起安装…"
                            promptInstallApk(activity, uploaded)
                        }
                    }
                },
                onIdleTimeout = {
                    activity.runOnUiThread {
                        if (!activity.isFinishing) {
                            statusView.text = "10 分钟无访问，局域网助手已自动关闭。"
                        }
                    }
                },
            )
            server = instance
            instance.start()
        }.getOrElse { err ->
            Toast.makeText(activity, "启动局域网助手失败：${err.message ?: err.javaClass.simpleName}", Toast.LENGTH_LONG).show()
            return
        }

        val activeServer = server ?: return
        val url = "http://$displayIp:$startedPort/?pin=${activeServer.pin}"
        val shortUrl = "http://$displayIp:$startedPort"
        val ssid = AirPlayPersistence.loadManualHotspotSsid(activity).ifBlank { "车机热点" }
        qrBitmap = runCatching { OfflineQrCode.renderBitmap(url, pixelSize = LegacyUiTheme.dp(activity, 240)) }.getOrNull()

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                LegacyUiTheme.dp(activity, 18),
                LegacyUiTheme.dp(activity, 14),
                LegacyUiTheme.dp(activity, 18),
                LegacyUiTheme.dp(activity, 14),
            )
        }

        if (qrBitmap != null) {
            val qrImage = ImageView(activity).apply {
                setImageBitmap(qrBitmap)
                setPadding(LegacyUiTheme.dp(activity, 8), LegacyUiTheme.dp(activity, 8), LegacyUiTheme.dp(activity, 8), LegacyUiTheme.dp(activity, 8))
                setBackgroundColor(android.graphics.Color.WHITE)
            }
            val qrPx = LegacyUiTheme.dp(activity, 210)
            root.addView(qrImage, LinearLayout.LayoutParams(qrPx, qrPx).apply {
                rightMargin = LegacyUiTheme.dp(activity, 18)
            })
        }

        val infoCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        val warn = if (bindIp == null) {
            "提示：当前未检测到已开启的热点网卡，请先打开车机热点后再扫码。\n\n"
        } else {
            ""
        }
        val guide = TextView(activity).apply {
            text = buildString {
                append(warn)
                appendLine("手机先连车机热点「$ssid」，然后用相机/浏览器扫码（无需车机联网）：")
                appendLine()
                appendLine("网址：$shortUrl")
                appendLine("一次性口令：${activeServer.pin}")
                appendLine()
                appendLine("支持功能：")
                appendLine("• 免 U 盘下载脱敏诊断报告（直接提 Issue）")
                appendLine("• 手机推送新版 APK 到车机安装")
                append("• 访问时自动校准断网车机时间")
            }
            textSize = 14f
            setTextColor(LegacyUiTheme.TEXT)
            setLineSpacing(LegacyUiTheme.dp(activity, 3).toFloat(), 1f)
        }
        statusView.text = "服务已就绪（关闭弹窗或 10 分钟无访问自动停止）"
        infoCol.addView(guide)
        infoCol.addView(
            statusView,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = LegacyUiTheme.dp(activity, 10)
            },
        )
        root.addView(infoCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val dialog = AlertDialog.Builder(activity)
            .setTitle("手机扫码助手（离线免 U 盘）")
            .setView(ScrollView(activity).apply { addView(root) })
            .setNegativeButton("停止并关闭", null)
            .create()
        dialog.setOnDismissListener {
            runCatching { activeServer.close() }
            runCatching { qrBitmap?.recycle() }
        }
        dialog.show()
    }

    private fun promptInstallApk(activity: Activity, uploaded: OfflineLanCompanionServer.UploadedApk) {
        val checkText = when (uploaded.checksumMatched) {
            true -> "SHA-256 校验：通过"
            false -> "SHA-256 校验：未通过"
            null -> "SHA-256：${uploaded.sha256.take(16)}…"
        }
        AlertDialog.Builder(activity)
            .setTitle("收到手机推送的安装包")
            .setMessage(
                "文件：${uploaded.file.name}\n" +
                    "大小：${uploaded.sizeBytes / 1024} KB\n" +
                    "$checkText\n\n" +
                    "点击“立即安装”将打开车机系统安装界面。",
            )
            .setPositiveButton("立即安装") { _, _ ->
                runCatching {
                    activity.startActivity(LegacyApkInstaller.buildInstallIntent(activity, uploaded.file))
                }.onFailure { err ->
                    Toast.makeText(activity, "无法打开安装器：${err.message ?: err.javaClass.simpleName}", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("稍后", null)
            .show()
    }
}
