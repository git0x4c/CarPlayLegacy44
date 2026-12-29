package com.shilapi.xcertplay.legacy

import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothManager
import android.text.InputType
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.shilapi.xcertplay.AirPlayPersistence
import com.shilapi.xcertplay.DiPlayPreferences
import com.shilapi.xcertplay.DiagnosticExportStore
import com.shilapi.xcertplay.DiagnosticStorageTargets
import com.shilapi.xcertplay.NightModePolicy
import com.shilapi.xcertplay.PhoneSyncedClock
import com.shilapi.xcertplay.airplay.SafeAreaRect
import com.shilapi.xcertplay.compat.systemService
import com.shilapi.xcertplay.orchestration.ManualHotspotBand
import com.shilapi.xcertplay.orchestration.ManualHotspotSecurity
import com.shilapi.xcertplay.orchestration.ManualHotspotValidation
import com.shilapi.xcertplay.orchestration.WirelessHotspotMode
import java.io.File
import java.util.concurrent.Executor

/**
 * Native-View dialogs (API 18/19 safe) for manual hotspot entry, multi-iPhone trust management,
 * custom night schedule, safe-area insets, custom car icon label, and U-disk config/APK backup.
 */
internal object LegacySettingsDialogs {
    fun showManualHotspotEditor(activity: Activity, onSaved: () -> Unit) {
        val currentSsid = AirPlayPersistence.loadManualHotspotSsid(activity)
        val currentPass = AirPlayPersistence.loadManualHotspotPassphrase(activity)
        val currentSec = AirPlayPersistence.loadManualHotspotSecurity(activity)
        val currentBand = AirPlayPersistence.loadManualHotspotBand(activity)

        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 20), dp(activity, 12), dp(activity, 20), dp(activity, 8))
        }
        container.addView(label(activity, "热点名称（SSID）"))
        val ssidInput = EditText(activity).apply {
            setText(currentSsid)
            hint = "与车机原厂热点名称完全一致"
            isSingleLine = true
        }
        container.addView(ssidInput)

        container.addView(label(activity, "热点密码（开放热点留空，WPA2 为 8–63 位）"))
        val passInput = EditText(activity).apply {
            setText(currentPass)
            hint = "8–63 位密码（无密码请留空）"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            isSingleLine = true
        }
        container.addView(passInput)

        val bands = listOf(ManualHotspotBand.AUTO, ManualHotspotBand.GHZ_2_4, ManualHotspotBand.GHZ_5)
        val bandNames = listOf("自动频段", "2.4 GHz", "5 GHz（更抗干扰）")
        var selectedBand = bands.indexOf(currentBand).coerceAtLeast(0)
        val bandBtn = TextView(activity).apply {
            text = "频段：${bandNames[selectedBand]}（点此切换）"
            textSize = 15f
            setTextColor(LegacyUiTheme.ACCENT)
            setPadding(0, dp(activity, 12), 0, dp(activity, 8))
            setOnClickListener {
                selectedBand = (selectedBand + 1) % bands.size
                text = "频段：${bandNames[selectedBand]}（点此切换）"
            }
        }
        container.addView(bandBtn)

        AlertDialog.Builder(activity)
            .setTitle("手动填写车机热点信息")
            .setView(ScrollView(activity).apply { addView(container) })
            .setPositiveButton("保存") { _, _ ->
                val ssid = ssidInput.text?.toString()?.trim().orEmpty()
                val pass = passInput.text?.toString().orEmpty()
                val err = ManualHotspotValidation.error(ssid, pass)
                if (err != null) {
                    Toast.makeText(activity, "保存失败：$err", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                val sec = when {
                    pass.isEmpty() -> ManualHotspotSecurity.OPEN
                    currentSec == ManualHotspotSecurity.OPEN -> ManualHotspotSecurity.WPA2
                    else -> currentSec
                }
                AirPlayPersistence.saveManualHotspotProfile(
                    context = activity,
                    ssid = ssid,
                    passphrase = pass,
                    security = sec,
                    band = bands[selectedBand],
                    channel = AirPlayPersistence.loadManualHotspotChannel(activity),
                )
                AirPlayPersistence.saveWirelessHotspotMode(activity, WirelessHotspotMode.MANUAL)
                Toast.makeText(activity, "已保存热点：$ssid", Toast.LENGTH_SHORT).show()
                onSaved()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    fun showTrustedPhonesDialog(activity: Activity, onSaved: () -> Unit) {
        val adapter = activity.systemService(BluetoothManager::class.java, "bluetooth")?.adapter
        if (adapter == null || !runCatching { adapter.isEnabled }.getOrDefault(false)) {
            Toast.makeText(activity, "请先打开车机蓝牙后再管理常用 iPhone", Toast.LENGTH_SHORT).show()
            return
        }
        val bonded = runCatching {
            adapter.bondedDevices.orEmpty().sortedWith(
                compareByDescending<android.bluetooth.BluetoothDevice> { LegacyAutoSetup.isDeviceConnected(it) }
                    .thenByDescending { LegacyAutoSetup.matchesIphoneName(it) }
                    .thenBy { (LegacyAutoSetup.deviceDisplayName(it) ?: "").lowercase() },
            )
        }.getOrDefault(emptyList())
        if (bonded.isEmpty()) {
            Toast.makeText(activity, "暂无已配对蓝牙设备，请先在车机蓝牙中配对 iPhone", Toast.LENGTH_LONG).show()
            return
        }
        val existingAddrs = DiPlayPreferences.trustedPhones(activity).map { it.address.uppercase() }.toSet()
        val checked = BooleanArray(bonded.size) { i -> bonded[i].address.uppercase() in existingAddrs }
        val names = bonded.map { dev ->
            val n = LegacyAutoSetup.deviceDisplayName(dev) ?: "已配对设备"
            val conn = if (LegacyAutoSetup.isDeviceConnected(dev)) "（已连接）" else ""
            "$n$conn"
        }.toTypedArray()

        AlertDialog.Builder(activity)
            .setTitle("常用 iPhone 管理（多手机家庭自动切换）")
            .setMultiChoiceItems(names, checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton("保存") { _, _ ->
                val chosen = bonded.indices
                    .filter { checked[it] }
                    .map { i ->
                        val d = bonded[i]
                        DiPlayPreferences.TrustedPhone(
                            address = d.address,
                            name = LegacyAutoSetup.deviceDisplayName(d) ?: "iPhone",
                        )
                    }
                DiPlayPreferences.saveTrustedPhones(activity, chosen)
                Toast.makeText(activity, "已保存 ${chosen.size} 台常用 iPhone（上车将自动连当前在线设备）", Toast.LENGTH_SHORT).show()
                onSaved()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    fun showNightWindowDialog(activity: Activity, onSaved: () -> Unit) {
        val currentStart = AirPlayPersistence.loadNightModeStartMinute(activity)
        val currentEnd = AirPlayPersistence.loadNightModeEndMinute(activity)
        val startPresets = NightModePolicy.START_PRESETS
        val startLabels = startPresets.map { "晚上 ${NightModePolicy.formatMinuteOfDay(it)} 进入深色" }.toTypedArray()
        val startIdx = startPresets.indexOf(currentStart).coerceAtLeast(0)

        AlertDialog.Builder(activity)
            .setTitle("第 1 步：选择进入夜间深色时间")
            .setSingleChoiceItems(startLabels, startIdx) { d1, whichStart ->
                d1.dismiss()
                val chosenStart = startPresets[whichStart]
                val endPresets = NightModePolicy.END_PRESETS
                val endLabels = endPresets.map { "次日 ${NightModePolicy.formatMinuteOfDay(it)} 切回浅色" }.toTypedArray()
                val endIdx = endPresets.indexOf(currentEnd).coerceAtLeast(0)
                AlertDialog.Builder(activity)
                    .setTitle("第 2 步：选择切回日间浅色时间")
                    .setSingleChoiceItems(endLabels, endIdx) { d2, whichEnd ->
                        d2.dismiss()
                        AirPlayPersistence.saveNightModeStartMinute(activity, chosenStart)
                        AirPlayPersistence.saveNightModeEndMinute(activity, endPresets[whichEnd])
                        AirPlayPersistence.saveNightModePolicy(activity, NightModePolicy.AUTO_TIME)
                        Toast.makeText(
                            activity,
                            "已设为 ${NightModePolicy.formatMinuteOfDay(chosenStart)}–${NightModePolicy.formatMinuteOfDay(endPresets[whichEnd])} 自动夜间模式",
                            Toast.LENGTH_SHORT,
                        ).show()
                        onSaved()
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    fun showOemLabelDialog(activity: Activity, onSaved: () -> Unit) {
        val input = EditText(activity).apply {
            setText(AirPlayPersistence.loadOemLabel(activity))
            hint = "例如：车机、吉利、原车"
            isSingleLine = true
        }
        val wrap = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 20), dp(activity, 12), dp(activity, 20), dp(activity, 4))
            addView(input)
        }
        AlertDialog.Builder(activity)
            .setTitle("CarPlay「返回原车」图标名称")
            .setMessage("显示在 CarPlay 桌面返回车机的图标下方（重连后生效）。")
            .setView(wrap)
            .setPositiveButton("保存") { _, _ ->
                val value = input.text?.toString()?.trim().orEmpty().ifBlank { AirPlayPersistence.DEFAULT_OEM_LABEL }.take(20)
                AirPlayPersistence.saveOemLabel(activity, value)
                Toast.makeText(activity, "已保存图标名称：$value", Toast.LENGTH_SHORT).show()
                onSaved()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    fun showSafeAreaDialog(activity: Activity, onSaved: () -> Unit) {
        val dm = activity.resources.displayMetrics
        val (savedW, savedH) = AirPlayPersistence.loadMaximumDetectedDisplay(activity)
        val refW = if (savedW > 0 && savedH > 0) savedW else dm.widthPixels.coerceAtLeast(800)
        val refH = if (savedW > 0 && savedH > 0) savedH else dm.heightPixels.coerceAtLeast(480)
        val existing = AirPlayPersistence.loadSafeAreaRect(activity, refW, refH)
        val curLeft = existing?.left ?: 0
        val curTop = existing?.top ?: 0
        val curRightInset = existing?.let { (refW - it.right).coerceAtLeast(0) } ?: 0
        val curBottomInset = existing?.let { (refH - it.bottom).coerceAtLeast(0) } ?: 0

        val presets = arrayOf(
            "全屏无边距（默认）",
            "顶部避让 48 px（防顶栏遮挡）",
            "底部避让 56 px（防底栏/空调条遮挡）",
            "左侧避让 72 px（防左侧原厂栏遮挡）",
            "自定义四周边距（像素）",
        )
        AlertDialog.Builder(activity)
            .setTitle("安全区边距（基准 ${refW}×${refH}）")
            .setItems(presets) { _, which ->
                when (which) {
                    0 -> {
                        AirPlayPersistence.clearSafeAreaRect(activity, refW, refH)
                        Toast.makeText(activity, "已恢复全屏无边距", Toast.LENGTH_SHORT).show()
                        onSaved()
                    }
                    1 -> saveInsets(activity, refW, refH, 0, 48, 0, 0, onSaved)
                    2 -> saveInsets(activity, refW, refH, 0, 0, 0, 56, onSaved)
                    3 -> saveInsets(activity, refW, refH, 72, 0, 0, 0, onSaved)
                    4 -> showCustomSafeAreaInputs(activity, refW, refH, curLeft, curTop, curRightInset, curBottomInset, onSaved)
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showCustomSafeAreaInputs(
        activity: Activity,
        refW: Int,
        refH: Int,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        onSaved: () -> Unit,
    ) {
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 20), dp(activity, 10), dp(activity, 20), dp(activity, 4))
        }
        fun numField(title: String, initial: Int): EditText {
            box.addView(label(activity, title))
            return EditText(activity).apply {
                inputType = InputType.TYPE_CLASS_NUMBER
                setText(initial.toString())
                isSingleLine = true
                box.addView(this)
            }
        }
        val lIn = numField("左侧避让（px）", left)
        val tIn = numField("顶部避让（px）", top)
        val rIn = numField("右侧避让（px）", right)
        val bIn = numField("底部避让（px）", bottom)
        AlertDialog.Builder(activity)
            .setTitle("自定义安全区边距（px）")
            .setView(ScrollView(activity).apply { addView(box) })
            .setPositiveButton("保存") { _, _ ->
                saveInsets(
                    activity,
                    refW,
                    refH,
                    lIn.text?.toString()?.toIntOrNull() ?: 0,
                    tIn.text?.toString()?.toIntOrNull() ?: 0,
                    rIn.text?.toString()?.toIntOrNull() ?: 0,
                    bIn.text?.toString()?.toIntOrNull() ?: 0,
                    onSaved,
                )
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun saveInsets(
        activity: Activity,
        refW: Int,
        refH: Int,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        onSaved: () -> Unit,
    ) {
        val l = left.coerceIn(0, refW / 3)
        val t = top.coerceIn(0, refH / 3)
        val r = (refW - right.coerceIn(0, refW / 3)).coerceAtLeast(l + 200)
        val b = (refH - bottom.coerceIn(0, refH / 3)).coerceAtLeast(t + 200)
        AirPlayPersistence.saveSafeAreaRect(activity, refW, refH, SafeAreaRect(l, t, r, b))
        Toast.makeText(activity, "已保存安全区（左$l 上$t 右${refW - r} 下${refH - b}）", Toast.LENGTH_SHORT).show()
        onSaved()
    }

    fun showConfigBackupRestoreMenu(activity: Activity, worker: Executor, onRestored: () -> Unit) {
        val actions = arrayOf(
            "导出配置到 U 盘（不含热点密码，适合分享）",
            "导出完整配置到 U 盘（含热点名称与密码，适合自用还原）",
            "从 U 盘 / 存储导入配置恢复",
        )
        AlertDialog.Builder(activity)
            .setTitle("离线配置备份与恢复")
            .setItems(actions) { _, which ->
                when (which) {
                    0 -> exportConfig(activity, worker, includeSecret = false)
                    1 -> exportConfig(activity, worker, includeSecret = true)
                    2 -> pickAndRestoreConfig(activity, worker, onRestored)
                }
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun exportConfig(activity: Activity, worker: Executor, includeSecret: Boolean) {
        val appContext = activity.applicationContext
        val stamp = PhoneSyncedClock.formatLocal(appContext, "yyyyMMdd-HHmmss")
        val suffix = if (includeSecret) "full" else "redacted"
        val fileName = "CarPlayLegacy44-config-$suffix-$stamp.json"
        Toast.makeText(activity, "正在导出配置…", Toast.LENGTH_SHORT).show()
        worker.execute {
            val outcome = runCatching {
                val json = OfflineConfigBackup.exportJson(appContext, includeHotspotSecret = includeSecret)
                val target = DiagnosticStorageTargets.discover(appContext).firstOrNull { !it.readOnly && !it.primary }
                    ?: DiagnosticStorageTargets.discover(appContext).firstOrNull { !it.readOnly }
                if (target != null) {
                    DiagnosticExportStore.writeSelectedDirectory(
                        target.directory,
                        fileName,
                        json,
                        OfflineConfigBackup.BACKUP_FOLDER_NAME,
                    )
                } else {
                    DiagnosticExportStore.writeNewVerifiedFile(
                        File(appContext.filesDir, OfflineConfigBackup.BACKUP_FOLDER_NAME),
                        fileName,
                        json,
                    )
                }
            }
            activity.runOnUiThread {
                if (activity.isFinishing) return@runOnUiThread
                outcome.onSuccess { file ->
                    AlertDialog.Builder(activity)
                        .setTitle("配置已导出")
                        .setMessage("已保存至：\n${file.path}\n\n大小：${file.length()} B")
                        .setPositiveButton("知道了", null)
                        .show()
                }.onFailure { err ->
                    AlertDialog.Builder(activity)
                        .setTitle("导出失败")
                        .setMessage(err.message ?: err.javaClass.simpleName)
                        .setPositiveButton("知道了", null)
                        .show()
                }
            }
        }
    }

    private fun pickAndRestoreConfig(activity: Activity, worker: Executor, onRestored: () -> Unit) {
        val appContext = activity.applicationContext
        worker.execute {
            val found = mutableListOf<File>()
            val roots = DiagnosticStorageTargets.discover(appContext).map { it.directory } + appContext.filesDir
            for (root in roots) {
                listOf(File(root, OfflineConfigBackup.BACKUP_FOLDER_NAME), root).forEach { dir ->
                    runCatching {
                        dir.listFiles()?.filter { it.isFile && it.name.endsWith(".json", ignoreCase = true) }
                            ?.let { found.addAll(it) }
                    }
                }
            }
            val unique = found.distinctBy { runCatching { it.canonicalPath }.getOrDefault(it.path) }
                .sortedByDescending { it.lastModified() }
            activity.runOnUiThread {
                if (activity.isFinishing) return@runOnUiThread
                if (unique.isEmpty()) {
                    AlertDialog.Builder(activity)
                        .setTitle("未找到配置备份文件")
                        .setMessage("请将 .json 配置备份文件放在 U 盘根目录或 ${OfflineConfigBackup.BACKUP_FOLDER_NAME} 目录后重试。")
                        .setPositiveButton("知道了", null)
                        .show()
                    return@runOnUiThread
                }
                val labels = unique.map { "${it.name}\n${it.parent}" }.toTypedArray()
                AlertDialog.Builder(activity)
                    .setTitle("选择要恢复的配置文件（${unique.size}）")
                    .setItems(labels) { _, idx ->
                        val file = unique[idx]
                        worker.execute {
                            val res = runCatching {
                                val text = OfflineConfigBackup.readUtf8Bounded(file)
                                OfflineConfigBackup.importJson(appContext, text)
                            }
                            activity.runOnUiThread {
                                if (activity.isFinishing) return@runOnUiThread
                                res.onSuccess { summary ->
                                    Toast.makeText(
                                        activity,
                                        "已恢复 ${summary.appliedFields} 项设置（方控 ${summary.restoredSteeringKeys} 项）",
                                        Toast.LENGTH_LONG,
                                    ).show()
                                    onRestored()
                                }.onFailure { err ->
                                    AlertDialog.Builder(activity)
                                        .setTitle("恢复失败")
                                        .setMessage(err.message ?: err.javaClass.simpleName)
                                        .setPositiveButton("知道了", null)
                                        .show()
                                }
                            }
                        }
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
        }
    }

    fun backupCurrentApkToUsb(activity: Activity, worker: Executor) {
        val appContext = activity.applicationContext
        Toast.makeText(activity, "正在备份当前 APK 到 U 盘…", Toast.LENGTH_SHORT).show()
        worker.execute {
            val outcome = runCatching {
                val target = DiagnosticStorageTargets.discover(appContext).firstOrNull { !it.readOnly && !it.primary }
                    ?: DiagnosticStorageTargets.discover(appContext).firstOrNull { !it.readOnly }
                    ?: throw java.io.IOException("未检测到可写的 U 盘或共享存储，请插入 FAT32 U 盘后重试。")
                LegacyApkInstaller.backupCurrentApk(
                    appContext,
                    File(target.directory, OfflineConfigBackup.BACKUP_FOLDER_NAME),
                )
            }
            activity.runOnUiThread {
                if (activity.isFinishing) return@runOnUiThread
                outcome.onSuccess { res ->
                    AlertDialog.Builder(activity)
                        .setTitle("当前 APK 备份完成")
                        .setMessage(
                            "已同时生成安装包与 .sha256 校验文件：\n" +
                                "• ${res.apkFile.path}\n" +
                                "• 大小：${res.sizeBytes / 1024} KB\n" +
                                "• SHA-256：${res.sha256.take(24)}…",
                        )
                        .setPositiveButton("知道了", null)
                        .show()
                }.onFailure { err ->
                    AlertDialog.Builder(activity)
                        .setTitle("APK 备份失败")
                        .setMessage(err.message ?: err.javaClass.simpleName)
                        .setPositiveButton("知道了", null)
                        .show()
                }
            }
        }
    }

    private fun label(activity: Activity, text: String) = TextView(activity).apply {
        this.text = text
        textSize = 13f
        setTextColor(LegacyUiTheme.MUTED)
        setPadding(0, dp(activity, 8), 0, dp(activity, 2))
    }

    private fun dp(activity: Activity, value: Int): Int = LegacyUiTheme.dp(activity, value)
}
