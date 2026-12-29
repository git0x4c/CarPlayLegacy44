package com.shilapi.xcertplay.legacy

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.view.KeyEvent
import android.widget.Toast

/**
 * Per-head-unit steering-wheel hardware key learning and dispatch.
 *
 * Aftermarket and OEM Android 4.3/4.4 head units emit wildly different vendor KeyEvent codes for
 * steering-wheel Voice, Play/Pause, Next, Previous, Home, and Back buttons. Drivers can learn
 * any key once in Settings without root or internet access.
 */
internal object SteeringKeyMap {
    private const val PREFS = "carplaylegacy44_steering_keys"

    enum class Action(val storageKey: String, val labelZh: String) {
        SIRI("siri", "唤起 Siri 语音"),
        PLAY_PAUSE("play_pause", "播放 / 暂停"),
        NEXT("next", "下一曲"),
        PREVIOUS("previous", "上一曲"),
        HOME("home", "CarPlay 主页"),
        BACK("back", "CarPlay 返回"),
        TOGGLE_NIGHT("toggle_night", "临时切换日夜模式"),
        ;
    }

    fun getKeyCode(context: Context, action: Action): Int {
        return context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getInt(action.storageKey, KeyEvent.KEYCODE_UNKNOWN)
    }

    fun setKeyCode(context: Context, action: Action, keyCode: Int) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val editor = prefs.edit()
        // Prevent duplicate binding of the same hardware keyCode to multiple actions.
        if (keyCode != KeyEvent.KEYCODE_UNKNOWN) {
            for (other in Action.values()) {
                if (other != action && prefs.getInt(other.storageKey, KeyEvent.KEYCODE_UNKNOWN) == keyCode) {
                    editor.remove(other.storageKey)
                }
            }
            editor.putInt(action.storageKey, keyCode)
        } else {
            editor.remove(action.storageKey)
        }
        editor.apply()
    }

    fun clearAll(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }

    fun allBindings(context: Context): Map<Action, Int> {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val out = LinkedHashMap<Action, Int>()
        for (action in Action.values()) {
            val code = prefs.getInt(action.storageKey, KeyEvent.KEYCODE_UNKNOWN)
            if (code != KeyEvent.KEYCODE_UNKNOWN) out[action] = code
        }
        return out
    }

    fun actionForKeyCode(context: Context, keyCode: Int): Action? {
        if (keyCode == KeyEvent.KEYCODE_UNKNOWN) return null
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        for (action in Action.values()) {
            if (prefs.getInt(action.storageKey, KeyEvent.KEYCODE_UNKNOWN) == keyCode) {
                return action
            }
        }
        return null
    }

    fun formatKeyCode(keyCode: Int): String {
        if (keyCode == KeyEvent.KEYCODE_UNKNOWN) return "默认 / 未学习"
        val name = runCatching { KeyEvent.keyCodeToString(keyCode) }.getOrNull().orEmpty()
        return if (name.startsWith("KEYCODE_")) "${name.removePrefix("KEYCODE_")} ($keyCode)" else "键值 $keyCode"
    }

    fun showLearnDialog(activity: Activity, onChanged: () -> Unit = {}) {
        val actions = Action.values()
        val labels = actions.map { action ->
            "${action.labelZh}  —  ${formatKeyCode(getKeyCode(activity, action))}"
        }.toTypedArray()

        AlertDialog.Builder(activity)
            .setTitle("方向盘按键学习（点选后按方向盘键）")
            .setItems(labels) { _, which ->
                showCaptureDialog(activity, actions[which]) {
                    onChanged()
                    showLearnDialog(activity, onChanged)
                }
            }
            .setNeutralButton("清除全部映射") { _, _ ->
                clearAll(activity)
                Toast.makeText(activity, "已恢复默认方向盘按键映射", Toast.LENGTH_SHORT).show()
                onChanged()
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun showCaptureDialog(activity: Activity, action: Action, onDone: () -> Unit) {
        val current = getKeyCode(activity, action)
        val dialog = AlertDialog.Builder(activity)
            .setTitle("学习：${action.labelZh}")
            .setMessage(
                "请现在按一下方向盘上要绑定的实体按键。\n\n" +
                    "当前键值：${formatKeyCode(current)}\n" +
                    "（注意：系统音量加减和系统返回键默认不捕获；若按下无反应说明原车未把该按键透传给应用。）",
            )
            .setNeutralButton("清除此项") { _, _ ->
                setKeyCode(activity, action, KeyEvent.KEYCODE_UNKNOWN)
                Toast.makeText(activity, "已清除「${action.labelZh}」自定义键值", Toast.LENGTH_SHORT).show()
                onDone()
            }
            .setNegativeButton("取消", null)
            .create()

        dialog.setOnKeyListener { d, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            if (keyCode == KeyEvent.KEYCODE_UNKNOWN ||
                keyCode == KeyEvent.KEYCODE_BACK ||
                keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
                keyCode == KeyEvent.KEYCODE_VOLUME_DOWN ||
                keyCode == KeyEvent.KEYCODE_VOLUME_MUTE ||
                keyCode == KeyEvent.KEYCODE_HOME ||
                keyCode == KeyEvent.KEYCODE_POWER
            ) {
                return@setOnKeyListener false
            }
            setKeyCode(activity, action, keyCode)
            Toast.makeText(
                activity,
                "已绑定「${action.labelZh}」→ ${formatKeyCode(keyCode)}",
                Toast.LENGTH_SHORT,
            ).show()
            d.dismiss()
            onDone()
            true
        }
        dialog.show()
    }
}
