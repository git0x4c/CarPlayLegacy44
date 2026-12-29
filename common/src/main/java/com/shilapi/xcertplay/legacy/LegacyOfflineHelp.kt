package com.shilapi.xcertplay.legacy

import android.app.Activity
import android.app.AlertDialog
import android.widget.ScrollView
import android.widget.TextView

/**
 * Pure-native offline Help & Troubleshooting Center so drivers on head units without internet
 * access can diagnose and solve common setup, hotspot, audio, clock, and boot issues in-car.
 */
internal object LegacyOfflineHelp {
    data class Topic(val title: String, val body: String, val openStaticIpGuide: Boolean = false)

    val topics: List<Topic> = listOf(
        Topic(
            title = "1. 首次使用三步走（快速上手）",
            body = """
                ① 在 iPhone 打开「设置 → 蓝牙」，与车机原厂蓝牙完成配对（不要先手动去连车机 Wi-Fi）。
                ② 打开 CarPlayLegacy44 首页，点「选择 iPhone」选中你的手机；家庭多台手机可在设置里配置「多台常用 iPhone」。
                ③ 点击「打开车机热点」并点「读取车机热点」保存；若固件拒绝自动读取，可点设置中的「手动填写热点信息」录入名称与密码。
                ④ 点击「连接 CarPlay」并在 iPhone 上允许 CarPlay 提示即可；想上车自动连，点首页「一键全开」。
            """.trimIndent(),
        ),
        Topic(
            title = "2. 断网车机连 CarPlay 后手机无法上网（4G/5G 保网指南）",
            body = """
                很多老车机没有流量或 SIM 卡已停机。手机连上“车机原厂热点”后，iPhone 默认会把上网流量发给没网的车机，导致导航/音乐转圈。

                两种解决办法：
                • 方案 A（推荐尝试）：在「设置 → 连接 → 热点方式」切为「本地直连（Wi-Fi Direct）」，不接管手机蜂窝流量；并开启「直连失败自动回退原厂热点」。
                • 方案 B（最稳通用）：若车机固件不支持直连，必须用原厂热点时，在 iPhone Wi-Fi 里将该热点的「配置 IP」设为「手动」，填好同网段 IP 和子网掩码，并将「路由器」彻底留空！

                点下方“打开手机保网静态 IP 卡片”可自动推算你当前车机的精确填写参数。
            """.trimIndent(),
            openStaticIpGuide = true,
        ),
        Topic(
            title = "3. 声音卡顿 / 蓝牙断续 / 导航无声",
            body = """
                • 最优方案（强烈推荐老车机）：进入「设置 → 音频与蓝牙」，开启「声音走车机蓝牙（仅画面与触控）」，把车机媒体音源切到蓝牙。所有音乐、导航和通话均直接走 iPhone ↔ 车机原厂蓝牙，极大降低老车机 CPU 与 Wi-Fi 负载。
                • 若必须用 CarPlay 软件出声：可把「音乐缓冲」调大到 500–800 ms，把分辨率调至 80%、帧率保持 30 fps，并使用设置里的「音频通道试音」核对出声通道。
                • 如果开启蓝牙音源后声音从手机外放，请检查 iPhone 蓝牙是否已连上车机音频，并确认车机已切到蓝牙音乐音源。
            """.trimIndent(),
        ),
        Topic(
            title = "4. 断网车机时钟归零 / 定时日夜模式不准",
            body = """
                老车机无网络校时且熄火后时钟常跳回 1970 或 2014 年。
                • 每次连接 CarPlay 时，本应用会自动读取 iPhone 下发的精确时间与时区（无需车机联网、无需 Root），自动修正「按时间自动日夜模式」及日志时间；
                • 也可以在设置页打开「手机扫码助手」，手机访问一次即完成校时；
                • 如果你的车机已 Root，可在「设置 → 离线时钟」尝试一键同步到车机系统时间；
                • 投屏中点浮球「日夜」仅本次临时切换，不会破坏你设定的自动定时策略。
            """.trimIndent(),
        ),
        Topic(
            title = "5. 无网免 U 盘取日志与推送新版 APK 升级",
            body = """
                没有 U 盘或不方便拔插时：
                1. 确保车机已开启热点，且手机已连接车机热点；
                2. 进入「设置 → 诊断与离线工具 → 启动手机扫码助手（免 U 盘）」；
                3. 手机扫车机屏幕上的离线二维码（无需车机联网），输入 4 位口令即可：
                   • 直接在手机上下载脱敏诊断报告 .txt 提交反馈；
                   • 把手机刚下好的新版 APK 直接上传到车机并一键触发安装！
            """.trimIndent(),
        ),
        Topic(
            title = "6. 开机自启失效 / 倒车后黑屏 / 画面图标太小",
            body = """
                • 开机自启没弹出：部分 Android 4.4 车机刚开机时桌面和蓝牙未就绪，请在「设置 → 连接与自动化」把「开机自启延迟」调为 5 秒或 10 秒，并保持「静默后台连接」为关闭状态。
                • 倒车影像切回黑屏或花屏：本版本已内置硬解输出看门狗与 Surface 恢复机制，切回后约 1–3 秒会自动请求关键帧恢复；也可点悬浮球「重连」快速刷新。
                • 800×480 / 1024×600 图标太小或边缘被遮挡：进入「设置 → 画面与显示」，调整「CarPlay 图标大小（大/中/小）」与「安全区边距」。
            """.trimIndent(),
        ),
        Topic(
            title = "7. 方向盘按键无响应（语音 / 切歌）",
            body = """
                不同品牌 Android 4.4 车机的方向盘键值各不相同。
                • 进入「设置 → 方向盘按键学习」，点选想绑定的动作（如唤起 Siri、播放/暂停、下一曲、上一曲、返回、切换日夜），然后按一下方向盘实体键即可记住键值。
                • 若原车未把方向盘语音键透传给第三方应用，也可以直接用投屏侧边悬浮球的「Siri」按钮触发。
            """.trimIndent(),
        ),
    )

    fun showDialog(activity: Activity) {
        val titles = topics.map { it.title }.toTypedArray()
        AlertDialog.Builder(activity)
            .setTitle("离线帮助与排障手册（无需联网）")
            .setItems(titles) { _, which ->
                showTopic(activity, topics[which])
            }
            .setPositiveButton("关闭", null)
            .show()
    }

    private fun showTopic(activity: Activity, topic: Topic) {
        val tv = TextView(activity).apply {
            text = topic.body
            textSize = 15f
            setTextColor(LegacyUiTheme.TEXT)
            setPadding(LegacyUiTheme.dp(activity, 20), LegacyUiTheme.dp(activity, 16), LegacyUiTheme.dp(activity, 20), LegacyUiTheme.dp(activity, 16))
            setLineSpacing(LegacyUiTheme.dp(activity, 4).toFloat(), 1f)
        }
        val builder = AlertDialog.Builder(activity)
            .setTitle(topic.title)
            .setView(ScrollView(activity).apply { addView(tv) })
            .setNegativeButton("返回目录") { _, _ -> showDialog(activity) }
            .setPositiveButton("知道了", null)
        if (topic.openStaticIpGuide) {
            builder.setNeutralButton("打开手机保网静态 IP 卡片") { _, _ ->
                StaticIpGuideCalculator.showDialog(activity)
            }
        }
        builder.show()
    }
}
