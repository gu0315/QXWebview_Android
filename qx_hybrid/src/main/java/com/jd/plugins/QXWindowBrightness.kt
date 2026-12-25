package com.jd.plugins

import android.content.Context
import android.content.res.Resources
import android.provider.Settings
import android.view.Window
import java.util.WeakHashMap

/** 只改当前窗口的亮度，不写系统设置。多个页面共用窗口时后设置的优先，全部释放后恢复宿主原值。仅在主线程使用。 */
internal object QXWindowBrightness {
    private class State(val original: Float) {
        val values = LinkedHashMap<Any, Float>()
    }

    private val windows = WeakHashMap<Window, State>()

    fun current(window: Window): Double {
        val own = window.attributes.screenBrightness
        val value = if (own >= 0) own else system(window.context)
        return Math.round(value.coerceIn(0f, 1f) * 100) / 100.0
    }

    fun hold(window: Window, owner: Any, value: Float) {
        val state = windows.getOrPut(window) { State(window.attributes.screenBrightness) }
        state.values.remove(owner)
        // 部分机型把 0 当作熄屏，保留最低一档。
        state.values[owner] = value.coerceAtLeast(1f / 255)
        apply(window, state.values.values.last())
    }

    fun release(window: Window, owner: Any) {
        val state = windows[window] ?: return
        state.values.remove(owner) ?: return
        if (state.values.isEmpty()) windows.remove(window)
        apply(window, state.values.values.lastOrNull() ?: state.original)
    }

    private fun apply(window: Window, value: Float) {
        window.attributes = window.attributes.apply { screenBrightness = value }
    }

    // 读取系统亮度无需权限。最大值通常为 255，部分机型更高。
    private fun system(context: Context): Float {
        val resources = Resources.getSystem()
        val id = resources.getIdentifier("config_screenBrightnessSettingMaximum", "integer", "android")
        val max = if (id != 0) resources.getInteger(id) else 255
        val value = Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
        return value.toFloat() / max
    }
}
